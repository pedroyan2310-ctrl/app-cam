package com.pedroyan.glasscam.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

object ImageUtils {

    private fun rotateIfNeeded(bitmap: Bitmap, rotationDegrees: Int): Bitmap {
        if (rotationDegrees == 0) return bitmap
        val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    /**
     * Converte o [ImageProxy] entregue pelo CameraX (JPEG, vindo do
     * `ImageCapture`) num [Bitmap] já rotacionado pra orientação correta, e
     * fecha o ImageProxy em seguida — quem chamar não precisa (e não deve)
     * chamar `image.close()` de novo.
     */
    fun imageProxyToBitmap(image: ImageProxy): Bitmap {
        try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw IllegalStateException("Não consegui decodificar o JPEG da câmera")
            return rotateIfNeeded(bitmap, image.imageInfo.rotationDegrees)
        } finally {
            image.close()
        }
    }

    /**
     * Converte um [ImageProxy] vindo do `ImageAnalysis` configurado com
     * `OUTPUT_IMAGE_FORMAT_RGBA_8888` num [Bitmap]. Usado só pelo buffer de
     * pré-roll da Live Photo — um único plano RGBA já pronto, então não
     * precisa de nenhuma conversão de cor manual (YUV->RGB é onde a maioria
     * dos bugs de "imagem embaçada/verde" de outros apps de câmera mora; o
     * CameraX já faz essa conversão internamente antes de entregar o frame).
     * NÃO fecha o ImageProxy — quem chamar é responsável por isso.
     */
    fun rgbaImageProxyToBitmap(image: ImageProxy): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPaddingInPixels = (rowStride - pixelStride * image.width) / pixelStride

        val paddedBitmap = Bitmap.createBitmap(
            image.width + rowPaddingInPixels,
            image.height,
            Bitmap.Config.ARGB_8888
        )
        buffer.rewind()
        paddedBitmap.copyPixelsFromBuffer(buffer)

        val cropped = if (rowPaddingInPixels == 0) {
            paddedBitmap
        } else {
            val crop = Bitmap.createBitmap(paddedBitmap, 0, 0, image.width, image.height)
            paddedBitmap.recycle()
            crop
        }
        return rotateIfNeeded(cropped, image.imageInfo.rotationDegrees)
    }

    /** Recomprime o bitmap final como JPEG, pronto pra gravar no MediaStore. */
    fun bitmapToJpegBytes(bitmap: Bitmap, quality: Int = 95): ByteArray {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
        return stream.toByteArray()
    }
}
