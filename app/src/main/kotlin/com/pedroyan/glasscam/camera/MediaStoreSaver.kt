package com.pedroyan.glasscam.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Único lugar do app que fala com o MediaStore. Em todas as versões do
 * Android suportadas aqui (26+) isso grava direto em Pictures/GlassCam ou
 * Movies/GlassCam e cai na galeria do sistema na hora — sem precisar de
 * WRITE_EXTERNAL_STORAGE no Android 10+ (scoped storage).
 */
object MediaStoreSaver {

    private const val RELATIVE_PICTURES = "Pictures/GlassCam"
    private const val RELATIVE_MOVIES = "Movies/GlassCam"

    private fun timestampName(prefix: String, extension: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(System.currentTimeMillis())
        return "${prefix}_$stamp.$extension"
    }

    /** Salva um JPEG já pronto (bytes) como uma nova foto na galeria. Retorna a Uri criada. */
    fun savePhoto(context: Context, jpegBytes: ByteArray, prefix: String = "GlassCam"): android.net.Uri {
        val name = timestampName(prefix, "jpg")
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PICTURES)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            } else {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "GlassCam"
                )
                if (!dir.exists()) dir.mkdirs()
                put(MediaStore.Images.Media.DATA, File(dir, name).absolutePath)
            }
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore recusou criar a foto")

        resolver.openOutputStream(uri)?.use { it.write(jpegBytes) }
            ?: throw IllegalStateException("Não consegui abrir stream de escrita para $uri")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return uri
    }

    fun saveBitmapAsPhoto(context: Context, bitmap: Bitmap, prefix: String = "GlassCam"): android.net.Uri =
        savePhoto(context, ImageUtils.bitmapToJpegBytes(bitmap), prefix)

    /**
     * Cria uma entrada de vídeo PENDING no MediaStore e devolve a Uri — é
     * nela que o `Recorder` do CameraX escreve diretamente via
     * `MediaStoreOutputOptions`. Chame [finishPendingVideo] quando a
     * gravação terminar.
     */
    fun createPendingVideoUri(context: Context, prefix: String = "GlassCam"): android.net.Uri {
        val name = timestampName(prefix, "mp4")
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, RELATIVE_MOVIES)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        return context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore recusou criar o vídeo")
    }

    fun finishPendingVideo(context: Context, uri: android.net.Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, values, null, null)
        }
    }

    /** Copia um arquivo de vídeo já gravado em disco (ex.: a Live Photo final) pra galeria. */
    fun saveVideoFile(context: Context, file: File, prefix: String = "GlassCam_Live"): android.net.Uri {
        val uri = createPendingVideoUri(context, prefix)
        context.contentResolver.openOutputStream(uri)?.use { out ->
            FileInputStream(file).use { input -> input.copyTo(out) }
        } ?: throw IllegalStateException("Não consegui abrir stream de escrita para $uri")
        finishPendingVideo(context, uri)
        return uri
    }
}
