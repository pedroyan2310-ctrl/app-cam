package com.pedroyan.glasscam

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pedroyan.glasscam.ui.CameraScreen
import com.pedroyan.glasscam.ui.theme.GlassAccent
import com.pedroyan.glasscam.ui.theme.GlassBackground
import com.pedroyan.glasscam.ui.theme.GlassCamTheme
import com.pedroyan.glasscam.ui.theme.GlassOnSurface
import com.pedroyan.glasscam.ui.theme.GlassOnSurfaceMuted

/**
 * Única activity do app — tudo é Compose, inclusive o fluxo de permissão
 * (câmera + microfone) que precisa passar antes de mostrar [CameraScreen].
 */
class MainActivity : ComponentActivity() {

    private val requiredPermissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GlassCamTheme {
                PermissionGate(requiredPermissions = requiredPermissions)
            }
        }
    }
}

@Composable
private fun PermissionGate(requiredPermissions: Array<String>) {
    val context = LocalContext.current

    fun hasAllPermissions() = requiredPermissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    var isGranted by remember { mutableStateOf(hasAllPermissions()) }
    var hasRequestedOnce by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasRequestedOnce = true
        isGranted = results.values.all { it }
    }

    LaunchedEffect(Unit) {
        if (!isGranted) {
            launcher.launch(requiredPermissions)
        }
    }

    when {
        isGranted -> CameraScreen()

        !hasRequestedOnce -> {
            // Ainda esperando a primeira resposta do diálogo do sistema.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(GlassBackground)
            )
        }

        else -> {
            val activity = context as? Activity
            val canAskAgain = activity != null && requiredPermissions.any {
                activity.shouldShowRequestPermissionRationale(it)
            }

            PermissionRationaleScreen(
                showSettingsPrompt = !canAskAgain,
                onRequestPermission = { launcher.launch(requiredPermissions) },
                onOpenSettings = {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", context.packageName, null)
                    }
                    context.startActivity(intent)
                }
            )
        }
    }
}

@Composable
private fun PermissionRationaleScreen(
    showSettingsPrompt: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GlassBackground)
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = stringResource(R.string.permission_rationale_title),
                color = GlassOnSurface,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(
                    if (showSettingsPrompt) R.string.permission_denied_settings else R.string.permission_rationale
                ),
                color = GlassOnSurfaceMuted,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = if (showSettingsPrompt) onOpenSettings else onRequestPermission,
                colors = ButtonDefaults.buttonColors(
                    containerColor = GlassAccent,
                    contentColor = GlassBackground
                )
            ) {
                Text(
                    text = stringResource(
                        if (showSettingsPrompt) R.string.open_settings else R.string.grant_permission
                    )
                )
            }
        }
    }
}
