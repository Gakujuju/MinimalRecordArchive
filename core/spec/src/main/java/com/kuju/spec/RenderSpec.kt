package com.kuju.spec

data class RenderSpec(
    val width: Int,
    val height: Int,
    val fps: Int,
    val durationSec: Int,
    val backgroundColor: Int,
    val effectType: EffectType,

    // テキスト
    val titleText: String = "MinimalRecordArchive",
    val subtitleText: String = "",
    val showMeta: Boolean = true,

    // A) 文字下プレート（半透明の帯）
    val plateStyle: PlateStyle = PlateStyle.SOFT,

    // B) フォント
    val fontStyle: FontStyle = FontStyle.SANS,

    // C) 背景プリセット
    val backgroundPreset: BackgroundPreset = BackgroundPreset.NIGHT,

    // フレーム（フィルム枠 / レターボックス）
    val frameStyle: FrameStyle = FrameStyle.OFF,

    // パーフォレーション（穴）
    val perforationStyle: PerforationStyle = PerforationStyle.OFF,
    val perforationShape: PerforationShape = PerforationShape.ROUND,
    val perforationSide: PerforationSide = PerforationSide.BOTH,

    // ダスト/キズ
    val dustStyle: DustStyle = DustStyle.OFF
)

enum class EffectType {
    NONE,
    MONOCHROME,
    SEPIA,
    FILM_GRAIN
}

enum class PlateStyle {
    OFF,
    SOFT,
    STRONG
}

enum class FontStyle {
    SANS,
    SERIF,
    MONO
}

enum class BackgroundPreset {
    NIGHT,
    SUNSET,
    FILM,
    NEON
}

enum class FrameStyle {
    OFF,
    FILM_FRAME,
    LETTERBOX
}

enum class PerforationStyle {
    OFF,
    SUBTLE,
    STRONG
}

enum class PerforationShape {
    ROUND,
    SQUARE
}

enum class PerforationSide {
    LEFT,
    RIGHT,
    BOTH
}

enum class DustStyle {
    OFF,
    SUBTLE,
    STRONG
}