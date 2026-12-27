package com.pedroyan.glasscam.camera

/** Os três modos de captura pedidos: foto parada, vídeo contínuo e "live photo". */
enum class CameraMode {
    PHOTO,
    VIDEO,
    LIVE
}

/** Predefinições de cor/efeito aplicadas no realce pós-captura. */
enum class FilterPreset {
    NORMAL,
    BLACK_AND_WHITE,
    VIVID,
    /** Brilho suave "vidro fosco": mistura a foto com uma versão desfocada dela mesma (efeito Orton), combinando com a estética "liquid glass" do app. */
    GLOW
}

/** Câmera traseira ou frontal — espelha o `CameraSelector` do CameraX sem vazar essa API pra UI. */
enum class LensFacing { BACK, FRONT }
