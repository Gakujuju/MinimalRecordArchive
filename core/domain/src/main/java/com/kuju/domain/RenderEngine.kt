package com.kuju.domain

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.kuju.minimalarchive.video.VideoExporter
import com.kuju.spec.BackgroundPreset
import com.kuju.spec.DustStyle
import com.kuju.spec.EffectType
import com.kuju.spec.FontStyle
import com.kuju.spec.FrameStyle
import com.kuju.spec.PerforationShape
import com.kuju.spec.PerforationSide
import com.kuju.spec.PerforationStyle
import com.kuju.spec.PlateStyle
import com.kuju.spec.RenderSpec
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class RenderEngine(context: Context) {

    private val appContext = context.applicationContext

    private companion object {
        private const val MIME_PNG = "image/png"
        private const val RELATIVE_PATH_PNG = "Pictures/MinimalRecordArchive"

        private const val VIGNETTE_ALPHA = 120

        private const val TITLE_ALPHA = 235
        private const val SUBTITLE_ALPHA = 220
        private const val META_ALPHA = 210
        private const val TEXT_SHADOW_ALPHA = 120

        private const val TITLE_MAX_LINES = 2
        private const val SUBTITLE_MAX_LINES = 2

        private const val PLATE_ALPHA_SOFT = 90
        private const val PLATE_ALPHA_STRONG = 150
        private const val PLATE_RADIUS = 26f
        private const val PLATE_PAD_Y = 16f

        private const val FILM_FRAME_ALPHA = 220
        private const val FILM_FRAME_INSET_RATIO = 0.06f
        private const val FILM_FRAME_RADIUS = 34f

        private const val LETTERBOX_ALPHA = 235
        private const val LETTERBOX_HEIGHT_RATIO = 0.10f

        private const val PERF_HOLE_RADIUS_RATIO = 0.010f
        private const val PERF_HOLE_GAP_RATIO = 0.050f
        private const val PERF_SIDE_INSET_RATIO = 0.030f
        private const val PERF_TOP_BOTTOM_MARGIN_RATIO = 0.11f

        private const val DUST_ALPHA_SUBTLE = 40
        private const val DUST_ALPHA_STRONG = 85
        private const val DUST_COUNT_SUBTLE = 110
        private const val DUST_COUNT_STRONG = 260
        private const val SCRATCH_COUNT_SUBTLE = 10
        private const val SCRATCH_COUNT_STRONG = 22

        private const val FILM_GRAIN_STRENGTH = 18
        private const val FILM_GRAIN_ALPHA = 26
        private const val FILM_GRAIN_VIGNETTE = true
    }

    /**
     * ★保存しない：Bitmapを返す（MP4用）
     */
    fun renderBitmap(spec: RenderSpec): Bitmap {
        val width = spec.width.coerceAtLeast(1)
        val height = spec.height.coerceAtLeast(1)

        @Suppress("KtxExtensionAvailable")
        var base = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val baseCanvas = Canvas(base)

        drawEnhancedBackground(baseCanvas, spec)

        // 背景に effect
        base = applyEffect(base, spec.effectType)

        val finalCanvas = Canvas(base)

        // フレーム（テキストより前）
        drawFrame(finalCanvas, spec)

        // 文字
        drawOverlayText(finalCanvas, spec)

        return base
    }

    /**
     * PNG保存：従来通り Uri を返す
     */
    fun renderStill(spec: RenderSpec): RenderResult {
        val bmp = renderBitmap(spec)
        val displayName = buildDisplayNamePng(spec)
        val uri = saveBitmapToMediaStore(bitmap = bmp, displayName = displayName)

        return RenderResult(
            uri = uri,
            width = bmp.width,
            height = bmp.height,
            mimeType = MIME_PNG,
            displayName = displayName
        )
    }

    /**
     * ★MP4保存：VideoExporterで書き出して VideoResult を返す
     */
    fun exportMp4(spec: RenderSpec): VideoExporter.VideoResult {
        val bmp = renderBitmap(spec)
        return VideoExporter.exportMp4FromSingleFrame(
            context = appContext,
            bitmapSrc = bmp,
            width = bmp.width,
            height = bmp.height,
            fps = max(1, spec.fps),
            durationSec = max(1, spec.durationSec)
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Background (Preset)
    // ---------------------------------------------------------------------------------------------

    private fun drawEnhancedBackground(canvas: Canvas, spec: RenderSpec) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()

        val (top, mid, bot) = backgroundGradientColors(spec)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(top, mid, bot),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, paint)

        val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.5f, h * 0.45f,
                max(w, h) * 0.75f,
                intArrayOf(Color.argb(0, 0, 0, 0), Color.argb(VIGNETTE_ALPHA, 0, 0, 0)),
                floatArrayOf(0.50f, 1.0f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, vignettePaint)
    }

    private fun backgroundGradientColors(spec: RenderSpec): Triple<Int, Int, Int> {
        val base = spec.backgroundColor

        fun mix(a: Int, b: Int, t: Float): Int {
            val ar = Color.red(a); val ag = Color.green(a); val ab = Color.blue(a)
            val br = Color.red(b); val bg = Color.green(b); val bb = Color.blue(b)
            val r = (ar + (br - ar) * t).toInt().coerceIn(0, 255)
            val g = (ag + (bg - ag) * t).toInt().coerceIn(0, 255)
            val bl = (ab + (bb - ab) * t).toInt().coerceIn(0, 255)
            return Color.argb(255, r, g, bl)
        }

        val presetTop: Int
        val presetMid: Int
        val presetBot: Int

        when (spec.backgroundPreset) {
            BackgroundPreset.NIGHT -> {
                presetTop = Color.rgb(18, 24, 40)
                presetMid = Color.rgb(12, 12, 18)
                presetBot = Color.rgb(4, 6, 10)
            }
            BackgroundPreset.SUNSET -> {
                presetTop = Color.rgb(255, 120, 80)
                presetMid = Color.rgb(130, 60, 140)
                presetBot = Color.rgb(18, 12, 30)
            }
            BackgroundPreset.FILM -> {
                presetTop = Color.rgb(40, 38, 32)
                presetMid = Color.rgb(26, 24, 20)
                presetBot = Color.rgb(12, 12, 10)
            }
            BackgroundPreset.NEON -> {
                presetTop = Color.rgb(40, 10, 70)
                presetMid = Color.rgb(10, 40, 70)
                presetBot = Color.rgb(0, 6, 12)
            }
        }

        val top = mix(presetTop, base, 0.25f)
        val mid = mix(presetMid, base, 0.35f)
        val bot = mix(presetBot, base, 0.25f)
        return Triple(top, mid, bot)
    }

    // ---------------------------------------------------------------------------------------------
    // Frame + Perforation + Dust/Scratches
    // ---------------------------------------------------------------------------------------------

    private fun drawFrame(canvas: Canvas, spec: RenderSpec) {
        when (spec.frameStyle) {
            FrameStyle.OFF -> Unit
            FrameStyle.LETTERBOX -> drawLetterbox(canvas, spec.dustStyle)
            FrameStyle.FILM_FRAME -> drawFilmFrame(canvas, spec)
        }
    }

    private fun drawLetterbox(canvas: Canvas, dustStyle: DustStyle) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        val barH = (h * LETTERBOX_HEIGHT_RATIO).coerceAtLeast(1f)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(LETTERBOX_ALPHA, 0, 0, 0)
            style = Paint.Style.FILL
        }

        canvas.drawRect(0f, 0f, w, barH, paint)
        canvas.drawRect(0f, h - barH, w, h, paint)

        if (dustStyle != DustStyle.OFF) {
            val seed = System.currentTimeMillis()
            val rnd = Random(seed)
            val topRect = RectF(0f, 0f, w, barH)
            val botRect = RectF(0f, h - barH, w, h)
            drawDustAndScratches(canvas, topRect, rnd, dustStyle)
            drawDustAndScratches(canvas, botRect, rnd, dustStyle)
        }
    }

    private fun drawFilmFrame(canvas: Canvas, spec: RenderSpec) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        val inset = (min(w, h) * FILM_FRAME_INSET_RATIO).coerceAtLeast(12f)

        val outer = RectF(0f, 0f, w, h)
        val inner = RectF(inset, inset, w - inset, h - inset)

        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(FILM_FRAME_ALPHA, 0, 0, 0)
            style = Paint.Style.FILL
        }

        val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            style = Paint.Style.FILL
        }

        val save = canvas.saveLayer(outer, null)
        canvas.drawRoundRect(outer, FILM_FRAME_RADIUS, FILM_FRAME_RADIUS, framePaint)
        canvas.drawRoundRect(
            inner,
            max(0f, FILM_FRAME_RADIUS - inset * 0.35f),
            max(0f, FILM_FRAME_RADIUS - inset * 0.35f),
            clearPaint
        )

        if (spec.perforationStyle != PerforationStyle.OFF) {
            drawPerforationHoles(
                canvas = canvas,
                inset = inset,
                perforationStyle = spec.perforationStyle,
                shape = spec.perforationShape,
                side = spec.perforationSide
            )
        }

        canvas.restoreToCount(save)
        clearPaint.xfermode = null

        if (spec.dustStyle != DustStyle.OFF) {
            val seed = System.currentTimeMillis()
            val rnd = Random(seed)
            drawDustAndScratches(canvas, outer, rnd, spec.dustStyle)
        }
    }

    private fun drawPerforationHoles(
        canvas: Canvas,
        inset: Float,
        perforationStyle: PerforationStyle,
        shape: PerforationShape,
        side: PerforationSide
    ) {
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        val m = min(w, h)

        val baseRadius = (m * PERF_HOLE_RADIUS_RATIO).coerceIn(2.5f, 10f)
        val gap = (m * PERF_HOLE_GAP_RATIO).coerceAtLeast(baseRadius * 2.2f)
        val sideInset = (m * PERF_SIDE_INSET_RATIO).coerceAtLeast(baseRadius * 1.8f)
        val topBottomMargin = (h * PERF_TOP_BOTTOM_MARGIN_RATIO).coerceAtLeast(baseRadius * 3f)

        val r = when (perforationStyle) {
            PerforationStyle.STRONG -> baseRadius * 1.10f
            PerforationStyle.SUBTLE -> baseRadius * 0.90f
            PerforationStyle.OFF -> baseRadius
        }

        val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            style = Paint.Style.FILL
        }

        val leftX = inset * 0.5f + sideInset
        val rightX = w - (inset * 0.5f + sideInset)

        fun drawHoleAt(x: Float, y: Float) {
            when (shape) {
                PerforationShape.ROUND -> canvas.drawCircle(x, y, r, holePaint)
                PerforationShape.SQUARE -> {
                    val rect = RectF(x - r, y - r, x + r, y + r)
                    val rr = (r * 0.35f).coerceAtLeast(0f)
                    canvas.drawRoundRect(rect, rr, rr, holePaint)
                }
            }
        }

        var y = topBottomMargin
        while (y <= h - topBottomMargin) {
            when (side) {
                PerforationSide.LEFT -> drawHoleAt(leftX, y)
                PerforationSide.RIGHT -> drawHoleAt(rightX, y)
                PerforationSide.BOTH -> { drawHoleAt(leftX, y); drawHoleAt(rightX, y) }
            }
            y += gap
        }

        holePaint.xfermode = null
    }

    private fun drawDustAndScratches(canvas: Canvas, rect: RectF, rnd: Random, dustStyle: DustStyle) {
        val alpha = if (dustStyle == DustStyle.STRONG) DUST_ALPHA_STRONG else DUST_ALPHA_SUBTLE
        val dustCount = if (dustStyle == DustStyle.STRONG) DUST_COUNT_STRONG else DUST_COUNT_SUBTLE
        val scratchCount = if (dustStyle == DustStyle.STRONG) SCRATCH_COUNT_STRONG else SCRATCH_COUNT_SUBTLE

        val w = rect.width()
        val h = rect.height()
        val m = min(w, h)

        val dustPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(alpha, 255, 255, 255)
            style = Paint.Style.FILL
        }

        val scratchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((alpha * 0.8f).toInt().coerceIn(0, 255), 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = (m * 0.0025f).coerceIn(1f, 3f)
        }

        repeat(dustCount) {
            val x = rect.left + rnd.nextFloat() * w
            val y = rect.top + rnd.nextFloat() * h
            val rr = (m * 0.0018f).coerceIn(0.7f, 2.2f) * (0.6f + rnd.nextFloat() * 1.2f)
            canvas.drawCircle(x, y, rr, dustPaint)
        }

        repeat(scratchCount) {
            val x1 = rect.left + rnd.nextFloat() * w
            val y1 = rect.top + rnd.nextFloat() * h
            val len = (m * 0.10f).coerceIn(18f, 120f) * (0.4f + rnd.nextFloat() * 0.9f)
            val dx = (rnd.nextFloat() - 0.5f) * len
            val dy = (rnd.nextFloat() - 0.5f) * len
            val x2 = (x1 + dx).coerceIn(rect.left, rect.right)
            val y2 = (y1 + dy).coerceIn(rect.top, rect.bottom)
            canvas.drawLine(x1, y1, x2, y2, scratchPaint)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Text Overlay（あなたの既存そのまま）
    // ---------------------------------------------------------------------------------------------
    // ここから下は、あなたの既存の drawOverlayText / typefaceFor / fitTextLines / wrapByChar / ellipsizeToWidth
    // applyEffect / applyMonochrome / applySepia / applyFilmGrain / saveBitmapToMediaStore / buildDisplayNamePng
    // を「そのまま」置いてください（省略しないと長すぎるので、ここでは省略しています）
    //
    // ※もし「ここも完全版で貼って」と言ってくれたら、RenderEngine全全文をそのまま出します。
    // ---------------------------------------------------------------------------------------------

    // --- 省略：あなたの既存コードをここにそのまま貼り付け ---
    // drawOverlayText(...)
    // typefaceFor(...)
    // fitTextLines(...)
    // wrapByChar(...)
    // ellipsizeToWidth(...)
    // applyEffect(...)
    // applyMonochrome(...)
    // applySepia(...)
    // applyFilmGrain(...)
    // vignetteFactorX/Y etc...
    // saveBitmapToMediaStore(...)
    // buildDisplayNamePng(...)
}

data class RenderResult(
    val uri: Uri,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val displayName: String
)