package com.pedroyan.glasscam.camera

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import kotlinx.coroutines.delay
import java.io.File
import java.nio.ByteBuffer

/**
 * Transforma os frames do [FrameRingBuffer] (o "antes" da Live Photo) num
 * MP4 curto, e depois junta esse MP4 com o vídeo gravado normalmente pelo
 * CameraX logo após o disparo (o "depois"), gerando um único arquivo
 * "antes + durante + depois" — o que o iPhone chama de Live Photo.
 *
 * É a parte mais experimental do app: encoding via MediaCodec com Surface de
 * entrada é um caminho padrão e bem documentado, mas nunca foi rodado neste
 * aparelho específico (chip Unisoc da linha POCO C71), e cada fabricante
 * tem suas folgas na implementação do encoder de hardware. Por isso todo o
 * processo é cercado de try/catch em [CameraController] — se o encode ou a
 * junção falhar por qualquer motivo, o app ainda salva a foto de capa e o
 * vídeo "depois" normalmente, só sem o trecho "antes". Ver README, seção
 * "Sobre o modo Live", pra mais detalhes e como testar isso primeiro.
 */
object LivePhotoEncoder {

    private const val TAG = "LivePhotoEncoder"
    private const val TIMEOUT_US = 10_000L

    /** Codifica a lista de bitmaps (mais antigo -> mais novo) como um MP4 mudo de [fps] quadros/s. */
    suspend fun encodeFramesToMp4(
        frames: List<Bitmap>,
        outputFile: File,
        fps: Int = 10,
        bitRate: Int = 4_000_000
    ) {
        if (frames.isEmpty()) return
        val width = frames.first().width
        val height = frames.first().height

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = codec.createInputSurface()
        codec.start()

        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()

        fun drain(endOfStream: Boolean) {
            if (endOfStream) codec.signalEndOfInputStream()
            while (true) {
                val outIndex = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!muxerStarted) { "Formato mudou duas vezes — inesperado" }
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outIndex >= 0 -> {
                        val encoded = codec.getOutputBuffer(outIndex)
                        if (encoded != null && bufferInfo.size > 0 && muxerStarted) {
                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, encoded, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                    }
                }
            }
        }

        try {
            val frameIntervalMs = 1000L / fps
            for (bitmap in frames) {
                val canvas = inputSurface.lockHardwareCanvas()
                try {
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }
                drain(endOfStream = false)
                // O encoder usa o relógio do sistema como timestamp de cada quadro
                // (via lockHardwareCanvas/unlockCanvasAndPost), então espaçamos o
                // envio pra o vídeo final sair na duração certa.
                delay(frameIntervalMs)
            }
            drain(endOfStream = true)
        } finally {
            runCatching { codec.stop() }
            codec.release()
            inputSurface.release()
            if (muxerStarted) runCatching { muxer.stop() }
            muxer.release()
        }
    }

    /**
     * Concatena vídeos MP4 (apenas a trilha de vídeo; áudio é ignorado de
     * propósito — a Live Photo não precisa de som e isso evita todo um
     * conjunto de problemas de sincronismo entre faixas de arquivos
     * codificados por fontes diferentes).
     */
    fun concatenateVideoTracks(inputs: List<File>, output: File) {
        require(inputs.isNotEmpty()) { "Precisa de pelo menos um arquivo" }

        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var outputTrack = -1
        var timeOffsetUs = 0L
        val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
        val bufferInfo = MediaCodec.BufferInfo()
        var muxerStarted = false

        try {
            inputs.forEachIndexed { fileIndex, file ->
                val extractor = MediaExtractor()
                extractor.setDataSource(file.absolutePath)

                var videoTrack = -1
                for (i in 0 until extractor.trackCount) {
                    val trackFormat = extractor.getTrackFormat(i)
                    val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/")) {
                        videoTrack = i
                        if (outputTrack == -1) {
                            outputTrack = muxer.addTrack(trackFormat)
                            muxer.start()
                            muxerStarted = true
                        }
                        break
                    }
                }

                if (videoTrack == -1) {
                    Log.w(TAG, "Arquivo ${file.name} não tem trilha de vídeo, pulando")
                    extractor.release()
                    return@forEachIndexed
                }

                extractor.selectTrack(videoTrack)
                var maxPtsThisFile = 0L
                while (true) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val samplePts = extractor.sampleTime + timeOffsetUs
                    bufferInfo.offset = 0
                    bufferInfo.size = size
                    bufferInfo.presentationTimeUs = samplePts
                    bufferInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(outputTrack, buffer, bufferInfo)
                    maxPtsThisFile = maxOf(maxPtsThisFile, samplePts)
                    extractor.advance()
                }
                extractor.release()
                // próximo arquivo começa logo depois do último quadro deste
                timeOffsetUs = maxPtsThisFile + (1_000_000L / 30)
            }
        } finally {
            if (muxerStarted) runCatching { muxer.stop() }
            muxer.release()
        }
    }
}
