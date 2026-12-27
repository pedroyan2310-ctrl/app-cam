package com.pedroyan.glasscam.camera

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.camera.core.Preview
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.pedroyan.glasscam.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Tudo que a tela (Compose) precisa pra se desenhar, num StateFlow só —
 * assim a UI inteira recompõe a partir de uma única fonte da verdade, em
 * vez de vários `mutableStateOf` soltos que podem ficar fora de sincronia.
 */
data class CameraUiState(
    val mode: CameraMode = CameraMode.PHOTO,
    val lensFacing: LensFacing = LensFacing.BACK,
    val filter: FilterPreset = FilterPreset.GLOW,
    val hdEnabled: Boolean = true,
    val aiEnhance: Boolean = true,
    val torchEnabled: Boolean = false,
    /** 0f..1f (igual ao slider na tela). 1:1 com [ImageEnhancer.process]. */
    val sharpness: Float = 0.6f,
    /** 0f..1f, 0.5 = neutro. Só vira -1f..1f (o que [ImageEnhancer] espera) na hora de processar. */
    val warmth: Float = 0.5f,
    /** 0f..1f, 0.5 = neutro. Só vira -1f..1f (o que [ImageEnhancer] espera) na hora de processar. */
    val brightness: Float = 0.55f,
    val showAdjustTray: Boolean = false,
    val isCameraReady: Boolean = false,
    val isCapturing: Boolean = false,
    val isRecordingVideo: Boolean = false,
    val canSwitchLens: Boolean = false,
    val hasFlash: Boolean = false,
    val lastMediaUri: Uri? = null
)

/**
 * Ponte entre a tela Compose e [CameraController]: guarda o estado de UI
 * (modo, filtro, ajustes), dispara capturas e roda [ImageEnhancer] fora da
 * main thread antes de salvar via [MediaStoreSaver]. A tela só observa
 * [uiState]/[events] e chama as funções públicas daqui — nada de CameraX
 * vaza pra camada de Compose.
 *
 * Pedir permissão de câmera/áudio é responsabilidade da tela: só chame
 * [bindToLifecycle] depois delas concedidas.
 */
class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Mensagens de "uma vez só" (snackbar): foto salva, erro, etc. — nunca refeitas num recompose. */
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var controller: CameraController? = null

    /**
     * Serializa toda chamada que mexe no binding de use cases do CameraX
     * (iniciar, trocar modo/lente/HD, tirar foto ou Live Photo). Sem isso,
     * dois toques rápidos em botões diferentes poderiam disparar dois
     * `bindToLifecycle` concorrentes — CameraController não se protege
     * sozinho disso.
     */
    private val cameraOpsMutex = Mutex()

    /** Liga a câmera de verdade; sem efeito se já estiver ligada. */
    fun bindToLifecycle(lifecycleOwner: LifecycleOwner) {
        if (controller != null) return
        val newController = CameraController(application, lifecycleOwner)
        controller = newController
        viewModelScope.launch {
            cameraOpsMutex.withLock {
                try {
                    newController.start()
                    _uiState.update {
                        it.copy(
                            isCameraReady = true,
                            hasFlash = newController.hasFlashUnit(),
                            canSwitchLens = newController.hasFrontCamera()
                        )
                    }
                } catch (e: Exception) {
                    _events.tryEmit(application.getString(R.string.camera_start_error, e.messageOrUnknown()))
                }
            }
        }
    }

    /** A tela chama isto assim que o `PreviewView` do Compose estiver pronto. */
    fun attachPreviewSurface(surfaceProvider: Preview.SurfaceProvider) {
        controller?.setSurfaceProvider(surfaceProvider)
    }

    fun setMode(mode: CameraMode) {
        val current = _uiState.value
        if (current.mode == mode || current.isRecordingVideo || current.isCapturing) return
        _uiState.update { it.copy(mode = mode) }
        viewModelScope.launch {
            cameraOpsMutex.withLock { controller?.setMode(mode) }
        }
    }

    fun setFilter(filter: FilterPreset) {
        _uiState.update { it.copy(filter = filter) }
    }

    fun toggleHd() {
        val current = _uiState.value
        if (current.isRecordingVideo || current.isCapturing) return
        val enabled = !current.hdEnabled
        _uiState.update { it.copy(hdEnabled = enabled) }
        viewModelScope.launch {
            cameraOpsMutex.withLock { controller?.setHdEnabled(enabled) }
        }
    }

    fun toggleLensFacing() {
        val current = _uiState.value
        if (current.isRecordingVideo || current.isCapturing) return
        val next = if (current.lensFacing == LensFacing.BACK) LensFacing.FRONT else LensFacing.BACK
        _uiState.update { it.copy(lensFacing = next, torchEnabled = false) }
        viewModelScope.launch {
            cameraOpsMutex.withLock { controller?.setLensFacing(next) }
        }
    }

    fun toggleTorch() {
        val enabled = !_uiState.value.torchEnabled
        _uiState.update { it.copy(torchEnabled = enabled) }
        controller?.setTorchEnabled(enabled)
    }

    fun toggleAiEnhance() {
        _uiState.update { it.copy(aiEnhance = !it.aiEnhance) }
    }

    fun toggleAdjustTray() {
        _uiState.update { it.copy(showAdjustTray = !it.showAdjustTray) }
    }

    /** value em 0f..1f — a tela manda direto o progresso do Slider, sem conversão. */
    fun setSharpness(value: Float) {
        _uiState.update { it.copy(sharpness = value.coerceIn(0f, 1f)) }
    }

    fun setWarmth(value: Float) {
        _uiState.update { it.copy(warmth = value.coerceIn(0f, 1f)) }
    }

    fun setBrightness(value: Float) {
        _uiState.update { it.copy(brightness = value.coerceIn(0f, 1f)) }
    }

    /** Botão único do obturador: o que acontece depende do [CameraUiState.mode] atual. */
    fun onShutterPressed() {
        val state = _uiState.value
        if (!state.isCameraReady || state.isCapturing) return
        when (state.mode) {
            CameraMode.PHOTO -> capturePhoto()
            CameraMode.VIDEO -> toggleVideoRecording()
            CameraMode.LIVE -> captureLivePhoto()
        }
    }

    private fun capturePhoto() {
        val cam = controller ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isCapturing = true) }
            try {
                val raw = cameraOpsMutex.withLock { cam.takePhoto() }
                val uri = enhanceAndSave(raw)
                _uiState.update { it.copy(lastMediaUri = uri) }
                _events.tryEmit(application.getString(R.string.saved_photo))
            } catch (e: Exception) {
                _events.tryEmit(application.getString(R.string.save_error, e.messageOrUnknown()))
            } finally {
                _uiState.update { it.copy(isCapturing = false) }
            }
        }
    }

    private fun toggleVideoRecording() {
        val cam = controller ?: return
        if (_uiState.value.isRecordingVideo) {
            cam.stopVideoRecording()
            return
        }
        _uiState.update { it.copy(isRecordingVideo = true) }
        cam.startVideoRecording { event ->
            when (event) {
                is VideoRecordState.Recording -> _uiState.update { it.copy(isRecordingVideo = true) }
                is VideoRecordState.Saved -> {
                    _uiState.update { it.copy(isRecordingVideo = false, lastMediaUri = event.uri) }
                    _events.tryEmit(application.getString(R.string.saved_video))
                }
                is VideoRecordState.Error -> {
                    _uiState.update { it.copy(isRecordingVideo = false) }
                    _events.tryEmit(application.getString(R.string.save_error, event.message))
                }
            }
        }
    }

    private fun captureLivePhoto() {
        val cam = controller ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isCapturing = true) }
            try {
                val result = cameraOpsMutex.withLock { cam.captureLivePhoto() }
                val photoUri = enhanceAndSave(result.coverBitmap)
                _uiState.update { it.copy(lastMediaUri = result.videoUri ?: photoUri) }
                _events.tryEmit(
                    application.getString(
                        if (result.preRollIncluded) R.string.saved_live else R.string.saved_live_no_preroll
                    )
                )
            } catch (e: Exception) {
                _events.tryEmit(application.getString(R.string.save_error, e.messageOrUnknown()))
            } finally {
                _uiState.update { it.copy(isCapturing = false) }
            }
        }
    }

    /** Nunca passa `null` pra um `%1$s` de string resource — o formatador do Android não aceita. */
    private fun Throwable.messageOrUnknown(): String = message ?: javaClass.simpleName

    /**
     * Roda [ImageEnhancer] fora da main thread — a convolução de nitidez é
     * pesada numa foto de 32MP — e salva o resultado via [MediaStoreSaver].
     * Usa o filtro/ajustes do momento em que a captura terminou (lidos de
     * novo aqui, não os de quando o disparo começou), pra refletir o que a
     * pessoa via na tela quando a foto saiu.
     */
    private suspend fun enhanceAndSave(raw: Bitmap): Uri {
        val state = _uiState.value
        val enhanced = withContext(Dispatchers.Default) {
            ImageEnhancer.process(
                source = raw,
                filter = state.filter,
                sharpness = state.sharpness,
                warmth = (state.warmth - 0.5f) * 2f,
                brightness = (state.brightness - 0.5f) * 2f,
                aiEnhance = state.aiEnhance
            )
        }
        return MediaStoreSaver.saveBitmapAsPhoto(application, enhanced)
    }

    override fun onCleared() {
        controller?.shutdown()
        controller = null
        super.onCleared()
    }
}
