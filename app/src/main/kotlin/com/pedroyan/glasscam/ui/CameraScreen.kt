package com.pedroyan.glasscam.ui

import android.content.Intent
import android.view.ViewGroup
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlipCameraAndroid
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pedroyan.glasscam.R
import com.pedroyan.glasscam.camera.CameraMode
import com.pedroyan.glasscam.camera.CameraUiState
import com.pedroyan.glasscam.camera.CameraViewModel
import com.pedroyan.glasscam.camera.FilterPreset
import com.pedroyan.glasscam.ui.theme.GlassAccent
import com.pedroyan.glasscam.ui.theme.GlassAccentSoft
import com.pedroyan.glasscam.ui.theme.GlassBackground
import com.pedroyan.glasscam.ui.theme.GlassBorder
import com.pedroyan.glasscam.ui.theme.GlassDanger
import com.pedroyan.glasscam.ui.theme.GlassOnSurface
import com.pedroyan.glasscam.ui.theme.GlassOnSurfaceMuted
import com.pedroyan.glasscam.ui.theme.GlassPanel
import com.pedroyan.glasscam.ui.theme.GlassSurface
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Tela única do app: visor em tela cheia (CameraX via [PreviewView]) com os
 * controles "liquid glass" sobrepostos (topo, badge de LIVE e doca inferior).
 *
 * Só fala com [CameraViewModel] — toda a lógica de câmera/captura/realce fica
 * lá, aqui é só estado -> composição e eventos de clique -> chamadas no VM.
 */
@Composable
fun CameraScreen(viewModel: CameraViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val previewView = remember {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    // Inicia a câmera uma única vez (a troca de modo/lente/HD depois disso
    // passa pelos métodos do próprio ViewModel, não por aqui de novo).
    LaunchedEffect(viewModel, lifecycleOwner) {
        viewModel.bindToLifecycle(lifecycleOwner)
    }

    // O PreviewView é criado antes da câmera terminar de inicializar (a ordem
    // entre o factory do AndroidView e este LaunchedEffect não é garantida),
    // então só entrega o surfaceProvider pro controller quando ele já existe
    // de verdade — reentra sempre que isCameraReady mudar.
    LaunchedEffect(viewModel, uiState.isCameraReady) {
        if (uiState.isCameraReady) {
            viewModel.attachPreviewSurface(previewView.surfaceProvider)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collectLatest { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    var flashTrigger by remember { mutableStateOf(false) }
    val flashAlpha by animateFloatAsState(
        targetValue = if (flashTrigger) 0.85f else 0f,
        animationSpec = tween(durationMillis = if (flashTrigger) 40 else 220),
        label = "capture-flash"
    )
    LaunchedEffect(uiState.isCapturing) {
        if (uiState.isCapturing && uiState.mode != CameraMode.VIDEO) {
            flashTrigger = true
            delay(60)
            flashTrigger = false
        }
    }

    val onOpenLastMedia: () -> Unit = {
        uiState.lastMediaUri?.let { uri ->
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, context.contentResolver.getType(uri) ?: "image/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GlassBackground)
    ) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )

        // Scrim leve no topo só pra manter os controles legíveis sobre cenas claras.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent)
                    )
                )
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White.copy(alpha = flashAlpha))
        )

        TopBar(
            uiState = uiState,
            onToggleFlash = viewModel::toggleTorch,
            onToggleHd = viewModel::toggleHd,
            onFlipCamera = viewModel::toggleLensFacing,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        )

        if (uiState.mode == CameraMode.LIVE) {
            LiveBadge(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 68.dp)
            )
        }

        BottomDock(
            uiState = uiState,
            viewModel = viewModel,
            onOpenLastMedia = onOpenLastMedia,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        )

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 340.dp, start = 16.dp, end = 16.dp)
        )
    }
}

@Composable
private fun TopBar(
    uiState: CameraUiState,
    onToggleFlash: () -> Unit,
    onToggleHd: () -> Unit,
    onFlipCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (uiState.hasFlash) {
            GlassIconToggle(
                checked = uiState.torchEnabled,
                onClick = onToggleFlash,
                icon = if (uiState.torchEnabled) Icons.Filled.FlashOn else Icons.Filled.FlashOff,
                contentDescription = stringResource(
                    if (uiState.torchEnabled) R.string.flash_on else R.string.flash_off
                )
            )
        } else {
            Spacer(modifier = Modifier.size(44.dp))
        }

        GlassPillToggle(
            checked = uiState.hdEnabled,
            label = stringResource(R.string.hd_toggle),
            onClick = onToggleHd
        )

        if (uiState.canSwitchLens) {
            GlassIconToggle(
                checked = false,
                onClick = onFlipCamera,
                icon = Icons.Filled.FlipCameraAndroid,
                contentDescription = stringResource(R.string.switch_camera)
            )
        } else {
            Spacer(modifier = Modifier.size(44.dp))
        }
    }
}

@Composable
private fun LiveBadge(modifier: Modifier = Modifier) {
    val infiniteTransition = rememberInfiniteTransition(label = "live-pulse")
    val dotAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "live-dot-alpha"
    )

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = GlassPanel,
        border = BorderStroke(1.dp, GlassBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .graphicsLayer { alpha = dotAlpha }
                    .clip(CircleShape)
                    .background(GlassDanger)
            )
            Text(
                text = stringResource(R.string.live_badge),
                color = GlassOnSurface,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun BottomDock(
    uiState: CameraUiState,
    viewModel: CameraViewModel,
    onOpenLastMedia: () -> Unit,
    modifier: Modifier = Modifier
) {
    val canChangeSetup = !uiState.isRecordingVideo && !uiState.isCapturing

    Column(
        modifier = modifier
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, GlassBackground.copy(alpha = 0.94f))
                )
            )
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        AnimatedVisibility(visible = uiState.showAdjustTray) {
            AdjustmentTray(
                uiState = uiState,
                onSharpness = viewModel::setSharpness,
                onWarmth = viewModel::setWarmth,
                onBrightness = viewModel::setBrightness,
                onToggleAi = viewModel::toggleAiEnhance,
                modifier = Modifier.fillMaxWidth()
            )
        }

        FilterChipsRow(
            selected = uiState.filter,
            onSelect = viewModel::setFilter,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        )

        ModeSwitcher(
            mode = uiState.mode,
            enabled = canChangeSetup,
            onModeChange = viewModel::setMode,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .alpha(if (canChangeSetup) 1f else 0.5f)
        )

        ShutterRow(
            uiState = uiState,
            onShutterPressed = viewModel::onShutterPressed,
            onToggleAdjustTray = viewModel::toggleAdjustTray,
            onOpenLastMedia = onOpenLastMedia,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun AdjustmentTray(
    uiState: CameraUiState,
    onSharpness: (Float) -> Unit,
    onWarmth: (Float) -> Unit,
    onBrightness: (Float) -> Unit,
    onToggleAi: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(GlassPanel)
            .border(1.dp, GlassBorder, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.ai_enhance_toggle),
                color = GlassOnSurface,
                style = MaterialTheme.typography.labelLarge
            )
            Switch(
                checked = uiState.aiEnhance,
                onCheckedChange = { onToggleAi() },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = GlassBackground,
                    checkedTrackColor = GlassAccent,
                    checkedBorderColor = GlassAccent,
                    uncheckedThumbColor = GlassOnSurfaceMuted,
                    uncheckedTrackColor = GlassSurface,
                    uncheckedBorderColor = GlassBorder
                )
            )
        }

        GlassSlider(
            label = stringResource(R.string.sharpness_label),
            value = uiState.sharpness,
            onValueChange = onSharpness
        )
        GlassSlider(
            label = stringResource(R.string.warmth_label),
            value = uiState.warmth,
            onValueChange = onWarmth
        )
        GlassSlider(
            label = stringResource(R.string.brightness_label),
            value = uiState.brightness,
            onValueChange = onBrightness
        )
    }
}

@Composable
private fun GlassSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, color = GlassOnSurfaceMuted, style = MaterialTheme.typography.labelMedium)
            Text(
                "${(value * 100).toInt()}%",
                color = GlassOnSurfaceMuted,
                style = MaterialTheme.typography.labelMedium
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = GlassAccent,
                activeTrackColor = GlassAccent,
                inactiveTrackColor = GlassBorder
            )
        )
    }
}

@Composable
private fun FilterChipsRow(
    selected: FilterPreset,
    onSelect: (FilterPreset) -> Unit,
    modifier: Modifier = Modifier
) {
    val filters = listOf(
        FilterPreset.NORMAL to stringResource(R.string.filter_normal),
        FilterPreset.BLACK_AND_WHITE to stringResource(R.string.filter_bw),
        FilterPreset.VIVID to stringResource(R.string.filter_vivid),
        FilterPreset.GLOW to stringResource(R.string.filter_glow)
    )
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        filters.forEach { (preset, label) ->
            val isSelected = preset == selected
            Surface(
                onClick = { onSelect(preset) },
                shape = RoundedCornerShape(50),
                color = if (isSelected) GlassAccent else GlassPanel,
                border = if (isSelected) null else BorderStroke(1.dp, GlassBorder),
                modifier = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 44.dp)
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (isSelected) GlassBackground else GlassOnSurfaceMuted,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun ModeSwitcher(
    mode: CameraMode,
    enabled: Boolean,
    onModeChange: (CameraMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val modes = listOf(
        CameraMode.PHOTO to stringResource(R.string.mode_photo),
        CameraMode.VIDEO to stringResource(R.string.mode_video),
        CameraMode.LIVE to stringResource(R.string.mode_live)
    )
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        modes.forEach { (candidateMode, label) ->
            val selected = candidateMode == mode
            Surface(
                onClick = { onModeChange(candidateMode) },
                enabled = enabled,
                shape = RoundedCornerShape(50),
                color = if (selected) GlassAccentSoft else Color.Transparent,
                modifier = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 44.dp)
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (selected) GlassAccent else GlassOnSurfaceMuted,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
        }
    }
}

@Composable
private fun ShutterRow(
    uiState: CameraUiState,
    onShutterPressed: () -> Unit,
    onToggleAdjustTray: () -> Unit,
    onOpenLastMedia: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            onClick = onOpenLastMedia,
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            color = GlassPanel,
            border = BorderStroke(1.dp, GlassBorder)
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    imageVector = Icons.Filled.PhotoLibrary,
                    contentDescription = stringResource(R.string.last_photo),
                    tint = GlassOnSurface,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        ShutterButton(uiState = uiState, onClick = onShutterPressed)

        Surface(
            onClick = onToggleAdjustTray,
            modifier = Modifier.size(48.dp),
            shape = CircleShape,
            color = if (uiState.showAdjustTray) GlassAccentSoft else GlassPanel,
            border = BorderStroke(1.dp, if (uiState.showAdjustTray) GlassAccent else GlassBorder)
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = stringResource(R.string.adjustments),
                    tint = if (uiState.showAdjustTray) GlassAccent else GlassOnSurface,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun ShutterButton(
    uiState: CameraUiState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val recordingVideo = uiState.mode == CameraMode.VIDEO && uiState.isRecordingVideo
    val ringColor = when {
        uiState.mode == CameraMode.LIVE -> GlassAccent
        recordingVideo -> GlassDanger
        else -> Color.White
    }
    val description = when (uiState.mode) {
        CameraMode.PHOTO -> stringResource(R.string.shutter)
        CameraMode.VIDEO -> stringResource(
            if (uiState.isRecordingVideo) R.string.shutter_video_stop else R.string.shutter_video_start
        )
        CameraMode.LIVE -> stringResource(R.string.shutter_live)
    }
    val innerShape = if (recordingVideo) RoundedCornerShape(8.dp) else CircleShape
    val innerSize = if (recordingVideo) 28.dp else 58.dp
    val innerColor = when (uiState.mode) {
        CameraMode.VIDEO -> GlassDanger
        CameraMode.LIVE -> GlassAccent
        CameraMode.PHOTO -> Color.White
    }

    Surface(
        onClick = onClick,
        enabled = uiState.isCameraReady && !uiState.isCapturing,
        modifier = modifier
            .size(76.dp)
            .semantics { contentDescription = description },
        shape = CircleShape,
        color = Color.Transparent,
        border = BorderStroke(4.dp, ringColor)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .size(innerSize)
                    .clip(innerShape)
                    .background(innerColor)
            )
        }
    }
}

@Composable
private fun GlassIconToggle(
    checked: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier.size(44.dp),
        shape = CircleShape,
        color = if (checked) GlassAccentSoft else GlassPanel,
        border = BorderStroke(1.dp, if (checked) GlassAccent else GlassBorder)
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (checked) GlassAccent else GlassOnSurface,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun GlassPillToggle(
    checked: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier.defaultMinSize(minWidth = 56.dp, minHeight = 44.dp),
        shape = RoundedCornerShape(50),
        color = if (checked) GlassAccentSoft else GlassPanel,
        border = BorderStroke(1.dp, if (checked) GlassAccent else GlassBorder)
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                color = if (checked) GlassAccent else GlassOnSurfaceMuted,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
