package com.pedroyan.glasscam.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val GlassColorScheme = darkColorScheme(
    primary = GlassAccent,
    onPrimary = GlassBackground,
    secondary = GlassAccentSoft,
    background = GlassBackground,
    onBackground = GlassOnSurface,
    surface = GlassSurface,
    onSurface = GlassOnSurface,
    surfaceVariant = GlassSurface,
    onSurfaceVariant = GlassOnSurfaceMuted,
    error = GlassDanger,
    outline = GlassBorder
)

/**
 * GlassCam é sempre escuro — a estética "liquid glass" depende do contraste
 * com o fundo quase preto, então ignora o tema claro/escuro do sistema de
 * propósito (ao contrário da maioria dos apps Material).
 */
@Composable
fun GlassCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = GlassColorScheme,
        content = content
    )
}
