package com.pedroyan.glasscam.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface VideoRecordState {
    data object Recording : VideoRecordState
    data class Saved(val uri: Uri?) : VideoRecordState
    data class Error(val message: String) : VideoRecordState
}

/** Resultado de [CameraController.captureLivePhoto]: a capa (sempre existe) + o vídeo (se deu certo salvar). */
data class LiveCaptureResult(
    val coverBitmap: Bitmap,
    val videoUri: Uri?,
    val preRollIncluded: Boolean
)

/**
 * Dono de todo o ciclo de vida do CameraX: liga a câmera, troca de
 * lente/modo, tira foto, grava vídeo e orquestra a captura da Live Photo.
 * A UI (Compose) só fala com isto e com [CameraViewModel] — nada de CameraX
 * vaza pra camada de tela.
 *
 * Importante pra um aparelho de entrada como o alvo deste app: cada modo
 * liga só os use cases que precisa (Foto = Preview+ImageCapture, Vídeo =
 * Preview+VideoCapture), porque câmeras de chips baratos costumas reportar
 * um "hardware level" (Camera2) que só garante combinações de 2 streams
 * simultâneos. O modo Live é o único que tenta 4 streams ao mesmo tempo
 * (Preview+ImageCapture+VideoCapture+ImageAnalysis do pré-roll) — se o
 * aparelho não aguentar, [bindUseCases] degrada sozinho, nesta ordem:
 * 4 streams -> 3 (sem pré-roll) -> 2 (só a foto de capa, como no modo Foto).
 */
class CameraController(
    private val appContext: Context,
    private val lifecycleOwner: LifecycleOwner
) {
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null

    val previewUseCase: Preview = Preview.Builder().build()
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null

    private var currentRecording: Recording? = null
    val livePreRollBuffer = FrameRingBuffer(maxFrames = LIVE_PREROLL_FRAMES)

    private var mode: CameraMode = CameraMode.PHOTO
    private var lensFacing: LensFacing = LensFacing.BACK
    private var hdEnabled: Boolean = true
    private var lastAnalysisFrameAtMs = 0L

    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainExecutor get() = ContextCompat.getMainExecutor(appContext)

    suspend fun start() {
        cameraProvider = awaitCameraProvider(appContext)
        bindUseCases()
    }

    fun setSurfaceProvider(provider: Preview.SurfaceProvider) {
        previewUseCase.setSurfaceProvider(provider)
    }

    suspend fun setMode(newMode: CameraMode) {
        if (mode == newMode) return
        mode = newMode
        bindUseCases()
    }

    suspend fun setLensFacing(facing: LensFacing) {
        if (lensFacing == facing) return
        lensFacing = facing
        bindUseCases()
    }

    suspend fun setHdEnabled(enabled: Boolean) {
        if (hdEnabled == enabled) return
        hdEnabled = enabled
        bindUseCases()
    }

    fun setTorchEnabled(enabled: Boolean) {
        camera?.cameraControl?.enableTorch(enabled)
    }

    fun hasFlashUnit(): Boolean = camera?.cameraInfo?.hasFlashUnit() == true

    /** true quando a lente atual tem câmera frontal disponível pra alternar. */
    fun hasFrontCamera(): Boolean =
        cameraProvider?.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) == true

    private suspend fun bindUseCases() = withContext(Dispatchers.Main.immediate) {
        val provider = cameraProvider ?: return@withContext
        val selector = if (lensFacing == LensFacing.BACK) {
            CameraSelector.DEFAULT_BACK_CAMERA
        } else {
            CameraSelector.DEFAULT_FRONT_CAMERA
        }

        val capture = buildImageCapture()
        val video = buildVideoCapture()
        imageCapture = capture
        videoCapture = video

        val fullUseCases: List<UseCase> = when (mode) {
            CameraMode.PHOTO -> listOf(previewUseCase, capture)
            CameraMode.VIDEO -> listOf(previewUseCase, video)
            CameraMode.LIVE -> listOf(previewUseCase, capture, video, buildImageAnalysis())
        }

        provider.unbindAll()
        camera = try {
            provider.bindToLifecycle(lifecycleOwner, selector, *fullUseCases.toTypedArray())
        } catch (e: Exception) {
            Log.w(TAG, "Bind com ${fullUseCases.size} use cases falhou (${e.message}); tentando uma combinação mais simples")
            provider.unbindAll()
            val reduced = fullUseCases.filterNot { it is ImageAnalysis }
            if (reduced.size < fullUseCases.size) {
                try {
                    provider.bindToLifecycle(lifecycleOwner, selector, *reduced.toTypedArray())
                } catch (e2: Exception) {
                    Log.w(TAG, "Ainda falhou sem o pré-roll (${e2.message}); caindo pra Preview+ImageCapture")
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, selector, previewUseCase, capture)
                }
            } else {
                throw e
            }
        }
    }

    private fun buildImageCapture(): ImageCapture =
        ImageCapture.Builder()
            .setCaptureMode(
                if (hdEnabled) ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            )
            // Sem ResolutionSelector/setTargetResolution de propósito: o
            // próprio CameraX já escolhe por padrão a maior resolução
            // disponível que bate com a proporção da tela — exatamente o
            // "HD máximo" pedido. O toggle de HD aqui controla velocidade x
            // qualidade do pipeline de captura; a diferença de tamanho de
            // arquivo final vem da qualidade de recompressão JPEG aplicada
            // em CameraViewModel.
            .build()

    private fun buildVideoCapture(): VideoCapture<Recorder> {
        val qualities = if (hdEnabled) {
            listOf(Quality.UHD, Quality.FHD, Quality.HD, Quality.SD)
        } else {
            listOf(Quality.SD, Quality.HD)
        }
        val qualitySelector = QualitySelector.fromOrderedList(
            qualities,
            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
        )
        val recorder = Recorder.Builder()
            .setExecutor(cameraExecutor)
            .setQualitySelector(qualitySelector)
            .build()
        return VideoCapture.withOutput(recorder)
    }

    private fun buildImageAnalysis(): ImageAnalysis {
        val analysis = ImageAnalysis.Builder()
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .setTargetResolution(Size(640, 480))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(cameraExecutor, ::onAnalysisFrame)
        return analysis
    }

    private fun onAnalysisFrame(imageProxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastAnalysisFrameAtMs < ANALYSIS_FRAME_INTERVAL_MS) {
            imageProxy.close()
            return
        }
        lastAnalysisFrameAtMs = now
        try {
            livePreRollBuffer.push(ImageUtils.rgbaImageProxyToBitmap(imageProxy))
        } catch (e: Exception) {
            Log.w(TAG, "Descartando frame de pré-roll da Live Photo: ${e.message}")
        } finally {
            imageProxy.close()
        }
    }

    /** Dispara a captura e devolve o bitmap decodificado (ainda sem nenhum realce aplicado). */
    suspend fun takePhoto(): Bitmap {
        val capture = imageCapture ?: error("Câmera ainda não está pronta")
        return suspendCancellableCoroutine { cont ->
            capture.takePicture(
                cameraExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        try {
                            cont.resume(ImageUtils.imageProxyToBitmap(image))
                        } catch (e: Exception) {
                            cont.resumeWithException(e)
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        cont.resumeWithException(exception)
                    }
                }
            )
        }
    }

    /** Modo Vídeo "de verdade": grava até [stopVideoRecording] ser chamado, com áudio, direto na galeria. */
    fun startVideoRecording(onEvent: (VideoRecordState) -> Unit) {
        val video = videoCapture ?: run {
            onEvent(VideoRecordState.Error("Câmera de vídeo ainda não está pronta"))
            return
        }
        val name = timestampedName("GlassCam")
        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/GlassCam")
            }
        }
        val outputOptions = MediaStoreOutputOptions.Builder(
            appContext.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(contentValues).build()

        currentRecording = video.output
            .prepareRecording(appContext, outputOptions)
            .withAudioEnabled()
            .start(mainExecutor) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> onEvent(VideoRecordState.Recording)
                    is VideoRecordEvent.Finalize -> {
                        currentRecording = null
                        if (event.hasError()) {
                            onEvent(VideoRecordState.Error(event.cause?.message ?: "erro ${event.error}"))
                        } else {
                            onEvent(VideoRecordState.Saved(event.outputResults.outputUri))
                        }
                    }
                    else -> Unit
                }
            }
    }

    fun stopVideoRecording() {
        currentRecording?.stop()
        currentRecording = null
    }

    /**
     * Orquestra a Live Photo inteira: pega o que já estava no buffer de
     * pré-roll, tira a foto de capa, grava um "pós-roll" mudo e curto, e
     * tenta juntar tudo num único vídeo. Qualquer etapa de pós-processamento
     * que falhar faz o resultado degradar (nunca perde a foto de capa).
     */
    suspend fun captureLivePhoto(): LiveCaptureResult {
        val preRollFrames = livePreRollBuffer.snapshot()
        val cover = takePhoto()

        val postRollFile = File(appContext.cacheDir, "live_post_${System.currentTimeMillis()}.mp4")
        val postRollOk = try {
            recordToFile(postRollFile, durationMs = LIVE_POSTROLL_MS, withAudio = false)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Pós-roll da Live Photo falhou, mantendo só a foto de capa: ${e.message}")
            false
        }
        if (!postRollOk) {
            return LiveCaptureResult(cover, videoUri = null, preRollIncluded = false)
        }

        val finalFile = File(appContext.cacheDir, "live_final_${System.currentTimeMillis()}.mp4")
        var preRollIncluded = false
        try {
            if (preRollFrames.size >= MIN_PREROLL_FRAMES) {
                val preRollFile = File(appContext.cacheDir, "live_pre_${System.currentTimeMillis()}.mp4")
                LivePhotoEncoder.encodeFramesToMp4(preRollFrames, preRollFile, fps = LIVE_PREROLL_FPS)
                LivePhotoEncoder.concatenateVideoTracks(listOf(preRollFile, postRollFile), finalFile)
                preRollFile.delete()
                preRollIncluded = true
            } else {
                postRollFile.copyTo(finalFile, overwrite = true)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Não consegui juntar o 'antes' com o 'depois', salvando só o 'depois': ${e.message}")
            postRollFile.copyTo(finalFile, overwrite = true)
            preRollIncluded = false
        }

        val uri = try {
            MediaStoreSaver.saveVideoFile(appContext, finalFile, prefix = "GlassCam_Live")
        } finally {
            postRollFile.delete()
            finalFile.delete()
        }
        return LiveCaptureResult(cover, uri, preRollIncluded)
    }

    private suspend fun recordToFile(file: File, durationMs: Long, withAudio: Boolean): File {
        val video = videoCapture ?: error("Câmera de vídeo ainda não está pronta")
        val finalized = CompletableDeferred<File>()
        val outputOptions = FileOutputOptions.Builder(file).build()
        var pending = video.output.prepareRecording(appContext, outputOptions)
        if (withAudio) pending = pending.withAudioEnabled()

        val recording = pending.start(mainExecutor) { event ->
            if (event is VideoRecordEvent.Finalize) {
                if (event.hasError()) {
                    finalized.completeExceptionally(RuntimeException("erro ${event.error}", event.cause))
                } else {
                    finalized.complete(file)
                }
            }
        }
        try {
            delay(durationMs)
        } finally {
            recording.stop()
        }
        return finalized.await()
    }

    fun shutdown() {
        cameraProvider?.unbindAll()
        livePreRollBuffer.clear()
        cameraExecutor.shutdown()
    }

    private fun timestampedName(prefix: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(System.currentTimeMillis())
        return "${prefix}_$stamp"
    }

    companion object {
        private const val TAG = "CameraController"
        private const val LIVE_PREROLL_FRAMES = 12
        private const val LIVE_PREROLL_FPS = 10
        private const val LIVE_POSTROLL_MS = 1300L
        private const val MIN_PREROLL_FRAMES = 4
        private const val ANALYSIS_FRAME_INTERVAL_MS = 1000L / LIVE_PREROLL_FPS

        suspend fun awaitCameraProvider(context: Context): ProcessCameraProvider =
            suspendCancellableCoroutine { cont ->
                val future = ProcessCameraProvider.getInstance(context)
                future.addListener(
                    { cont.resume(future.get()) },
                    ContextCompat.getMainExecutor(context)
                )
            }
    }
}
