package com.pedroyan.glasscam.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode

/**
 * Todo o realce de imagem roda aqui, em cima de um [Bitmap] já decodificado —
 * nada de GPU/shader, só `ColorMatrix` (rápido, built-in) e um filtro de
 * nitidez por convolução escrito à mão (mais pesado, então sempre chamado
 * fora da main thread pelo ViewModel).
 *
 * "Realce IA" (ver [autoEnhance]) não é uma rede neural — é um pipeline
 * clássico de visão computacional (balanço de branco "gray world" + alongamento
 * de contraste + nitidez leve). Dá resultado parecido com o que câmeras
 * automáticas fazem, sem precisar embarcar um modelo treinado. Se um dia
 * quiser trocar por um modelo de verdade (TensorFlow Lite, por exemplo), é
 * só substituir o corpo desta função mantendo a assinatura.
 */
object ImageEnhancer {

    fun process(
        source: Bitmap,
        filter: FilterPreset,
        sharpness: Float,
        warmth: Float,
        brightness: Float,
        aiEnhance: Boolean
    ): Bitmap {
        var result = source
        if (warmth != 0f) result = adjustWarmth(result, warmth)
        if (brightness != 0f) result = adjustBrightness(result, brightness)
        result = when (filter) {
            FilterPreset.BLACK_AND_WHITE -> toGrayscale(result)
            FilterPreset.VIVID -> toVivid(result)
            FilterPreset.GLOW -> glow(result)
            FilterPreset.NORMAL -> result
        }
        if (aiEnhance) result = autoEnhance(result)
        if (sharpness > 0f) result = sharpen(result, sharpness)
        return result
    }

    fun toGrayscale(bitmap: Bitmap): Bitmap =
        applyColorMatrix(bitmap, ColorMatrix().apply { setSaturation(0f) })

    fun toVivid(bitmap: Bitmap): Bitmap =
        applyColorMatrix(bitmap, ColorMatrix().apply { setSaturation(1.45f) })

    /**
     * Efeito "Orton": desfoca uma cópia da foto e mistura de volta em modo
     * SCREEN (clareia sem lavar as cores), criando aquele brilho difuso de
     * vidro fosco que combina com a estética "liquid glass" do app.
     */
    fun glow(bitmap: Bitmap, radius: Int = 18, blend: Float = 0.45f): Bitmap {
        val blurred = boxBlur(bitmap, radius)
        val result = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            alpha = (blend.coerceIn(0f, 1f) * 255).toInt()
        }
        canvas.drawBitmap(blurred, 0f, 0f, paint)
        return result
    }

    /** amount em [-1, 1]: negativo esfria (mais azul), positivo esquenta (mais âmbar). */
    fun adjustWarmth(bitmap: Bitmap, amount: Float): Bitmap {
        val a = amount.coerceIn(-1f, 1f)
        val matrix = ColorMatrix(
            floatArrayOf(
                1f + 0.25f * a, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f - 0.25f * a, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        return applyColorMatrix(bitmap, matrix)
    }

    /** amount em [-1, 1]. */
    fun adjustBrightness(bitmap: Bitmap, amount: Float): Bitmap {
        val translate = amount.coerceIn(-1f, 1f) * 80f
        val matrix = ColorMatrix(
            floatArrayOf(
                1f, 0f, 0f, 0f, translate,
                0f, 1f, 0f, 0f, translate,
                0f, 0f, 1f, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        return applyColorMatrix(bitmap, matrix)
    }

    /** amount em [0, 1]. Convolução 3x3 de unsharp mask, feita à mão (sem RenderScript, que está deprecated). */
    fun sharpen(bitmap: Bitmap, amount: Float): Bitmap {
        val k = amount.coerceIn(0f, 1f)
        if (k == 0f) return bitmap

        val w = bitmap.width
        val h = bitmap.height
        val src = IntArray(w * h)
        bitmap.getPixels(src, 0, w, 0, 0, w, h)
        val dst = src.copyOf()
        val centerWeight = 1f + 4f * k

        for (y in 1 until h - 1) {
            val rowOffset = y * w
            for (x in 1 until w - 1) {
                val idx = rowOffset + x
                val center = src[idx]
                val top = src[idx - w]
                val bottom = src[idx + w]
                val left = src[idx - 1]
                val right = src[idx + 1]

                val r = sharpenChannel(center, top, bottom, left, right, 16, centerWeight, k)
                val g = sharpenChannel(center, top, bottom, left, right, 8, centerWeight, k)
                val b = sharpenChannel(center, top, bottom, left, right, 0, centerWeight, k)
                val a = (center ushr 24) and 0xFF

                dst[idx] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(dst, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun sharpenChannel(
        center: Int,
        top: Int,
        bottom: Int,
        left: Int,
        right: Int,
        shift: Int,
        centerWeight: Float,
        k: Float
    ): Int {
        fun c(p: Int) = (p shr shift) and 0xFF
        val value = c(center) * centerWeight - (c(top) + c(bottom) + c(left) + c(right)) * k
        return value.toInt().coerceIn(0, 255)
    }

    /**
     * Balanço de branco "gray world" (assume que a média da cena deveria ser
     * cinza neutro) + um leve alongamento de contraste + nitidez sutil.
     * Roda sobre uma amostra dos pixels pra não pesar demais numa foto de
     * 32MP — só a média é amostrada, o resultado final é aplicado na imagem
     * inteira via ColorMatrix (que é rápido, independente do tamanho).
     */
    fun autoEnhance(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var samples = 0
        val step = maxOf(1, pixels.size / 200_000)
        var i = 0
        while (i < pixels.size) {
            val p = pixels[i]
            sumR += (p shr 16) and 0xFF
            sumG += (p shr 8) and 0xFF
            sumB += p and 0xFF
            samples++
            i += step
        }
        val avgR = (sumR.toDouble() / samples).coerceAtLeast(1.0)
        val avgG = (sumG.toDouble() / samples).coerceAtLeast(1.0)
        val avgB = (sumB.toDouble() / samples).coerceAtLeast(1.0)
        val avgGray = (avgR + avgG + avgB) / 3.0

        val gainR = (avgGray / avgR).coerceIn(0.85, 1.2).toFloat()
        val gainG = (avgGray / avgG).coerceIn(0.85, 1.2).toFloat()
        val gainB = (avgGray / avgB).coerceIn(0.85, 1.2).toFloat()

        val whiteBalanced = applyColorMatrix(
            bitmap,
            ColorMatrix(
                floatArrayOf(
                    gainR, 0f, 0f, 0f, 0f,
                    0f, gainG, 0f, 0f, 0f,
                    0f, 0f, gainB, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        val contrasted = applyColorMatrix(whiteBalanced, contrastMatrix(1.08f))
        return sharpen(contrasted, 0.2f)
    }

    private fun contrastMatrix(contrast: Float): ColorMatrix {
        val translate = (1 - contrast) * 128f
        return ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    private fun applyColorMatrix(bitmap: Bitmap, matrix: ColorMatrix): Bitmap {
        val result = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(matrix) }
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        return result
    }

    /**
     * Blur simples de três passadas de box-blur (aproxima um Gaussian blur,
     * técnica clássica, sem dependências externas). Usado tanto pro fundo do
     * efeito Blur/retrato quanto poderia servir de base pra outros efeitos.
     */
    fun boxBlur(bitmap: Bitmap, radius: Int): Bitmap {
        if (radius <= 0) return bitmap
        val w = bitmap.width
        val h = bitmap.height
        var pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        repeat(3) {
            pixels = boxBlurPass(pixels, w, h, radius, horizontal = true)
            pixels = boxBlurPass(pixels, w, h, radius, horizontal = false)
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun boxBlurPass(src: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean): IntArray {
        val dst = IntArray(src.size)
        val lineLength = if (horizontal) w else h
        val lineCount = if (horizontal) h else w

        for (line in 0 until lineCount) {
            var sumA = 0; var sumR = 0; var sumG = 0; var sumB = 0
            fun indexAt(pos: Int) = if (horizontal) line * w + pos else pos * w + line

            // janela inicial
            for (pos in -radius..radius) {
                val clamped = pos.coerceIn(0, lineLength - 1)
                val p = src[indexAt(clamped)]
                sumA += (p ushr 24) and 0xFF
                sumR += (p shr 16) and 0xFF
                sumG += (p shr 8) and 0xFF
                sumB += p and 0xFF
            }
            val windowSize = radius * 2 + 1
            for (pos in 0 until lineLength) {
                val idx = indexAt(pos)
                dst[idx] = ((sumA / windowSize) shl 24) or
                    ((sumR / windowSize) shl 16) or
                    ((sumG / windowSize) shl 8) or
                    (sumB / windowSize)

                val addPos = (pos + radius + 1).coerceAtMost(lineLength - 1)
                val removePos = (pos - radius).coerceAtLeast(0)
                val addPixel = src[indexAt(addPos)]
                val removePixel = src[indexAt(removePos)]
                sumA += ((addPixel ushr 24) and 0xFF) - ((removePixel ushr 24) and 0xFF)
                sumR += ((addPixel shr 16) and 0xFF) - ((removePixel shr 16) and 0xFF)
                sumG += ((addPixel shr 8) and 0xFF) - ((removePixel shr 8) and 0xFF)
                sumB += (addPixel and 0xFF) - (removePixel and 0xFF)
            }
        }
        return dst
    }
}
