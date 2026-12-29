package com.morgan.minimallauncher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.content.ContextCompat
import androidx.core.graphics.PathParser

/**
 * The home screen's app tiles, Apple TV style: a solid colour and the app's own logo, nothing else. The logos are the
 * Simple Icons shapes (free to use). An app that isn't here keeps its own TV banner.
 * Sizes are for the 250 x 150 tile the design was drawn at.
 */
object BrandTiles {
    /** The corner rounding of a home tile, as a share of its height (27 of 150). */
    const val ROUND = 0.18f

    private class Brand(val top: Long, val bottom: Long, val ink: Long, val size: Float, val path: String)

    private val NETFLIX = Brand(0xFF1D1D1F, 0xFF000000, 0xFFE50914, 92f,
        "m5.398 0 8.348 23.602c2.346.059 4.856.398 4.856.398L10.113 0H5.398zm8.489 0v9.172l4.715 13.33V0h-4.715zM5.398 1.5V24c1.873-.225 2.81-.312 4.715-.398V14.83L5.398 1.5z")
    private val YOUTUBE = Brand(0xFFFFFFFF, 0xFFECECEE, 0xFFFF0033, 116f,
        "M23.498 6.186a3.016 3.016 0 0 0-2.122-2.136C19.505 3.545 12 3.545 12 3.545s-7.505 0-9.377.505A3.017 3.017 0 0 0 .502 6.186C0 8.07 0 12 0 12s0 3.93.502 5.814a3.016 3.016 0 0 0 2.122 2.136c1.871.505 9.376.505 9.376.505s7.505 0 9.377-.505a3.015 3.015 0 0 0 2.122-2.136C24 15.93 24 12 24 12s0-3.93-.502-5.814zM9.545 15.568V8.432L15.818 12l-6.273 3.568z")
    private val SPOTIFY = Brand(0xFF2BE36F, 0xFF17B650, 0xFFFFFFFF, 92f,
        "M12 0C5.4 0 0 5.4 0 12s5.4 12 12 12 12-5.4 12-12S18.66 0 12 0zm5.521 17.34c-.24.359-.66.48-1.021.24-2.82-1.74-6.36-2.101-10.561-1.141-.418.122-.779-.179-.899-.539-.12-.421.18-.78.54-.9 4.56-1.021 8.52-.6 11.64 1.32.42.18.479.659.301 1.02zm1.44-3.3c-.301.42-.841.6-1.262.3-3.239-1.98-8.159-2.58-11.939-1.38-.479.12-1.02-.12-1.14-.6-.12-.48.12-1.021.6-1.141C9.6 9.9 15 10.561 18.72 12.84c.361.181.54.78.241 1.2zm.12-3.36C15.24 8.4 8.82 8.16 5.16 9.301c-.6.179-1.2-.181-1.38-.721-.18-.601.18-1.2.72-1.381 4.26-1.26 11.28-1.02 15.721 1.621.539.3.719 1.02.419 1.56-.299.421-1.02.599-1.559.3z")
    private val TWITCH = Brand(0xFFA970FF, 0xFF7A34E8, 0xFFFFFFFF, 84f,
        "M11.571 4.714h1.715v5.143H11.57zm4.715 0H18v5.143h-1.714zM6 0L1.714 4.286v15.428h5.143V24l4.286-4.286h3.428L22.286 12V0zm14.571 11.143l-3.428 3.428h-3.429l-3 3v-3H6.857V1.714h13.714Z")
    private val SURFSHARK = Brand(0xFF2EE0CF, 0xFF0FA9A0, 0xFFFFFFFF, 86f,
        "M11.47 0C7.815.2 6.3 2.293 5.872 3.43c-1.615 4.866-3.127 14.325-3.33 15.662-.201 1.31-.228 2.119-.228 2.119 0 .328.026.705.102 1.059.454 1.286 1.792 2.37 4.768 1.287a192.353 192.353 0 0 0 9.533-4.44c1.387-.807 3.227-2.32 4.236-4.312.404-.807.682-1.716.733-2.65v-.452c-.026-2.295-.052-4.692-.204-7.013 0 0-.125-1.488-.2-2.017-.076-.53-.177-.733-.177-.733C20.626.906 19.693.38 18.71.126 18.23.026 17.7.024 17.095 0Zm4.692 4.44h.252c.277 0 .48.2.48.452V6.53c0 .252-.203.455-.48.455h-.252c-1.589 0-2.875 1.26-2.875 2.8v2.498c0 2.976-2.472 5.37-5.498 5.37h-.254c-.277 0-.478-.2-.478-.452v-1.64c0-.253.226-.454.478-.454h.254c1.589 0 2.875-1.262 2.875-2.8V9.81c0-2.977 2.472-5.373 5.498-5.373z")
    private val PLAY = Brand(0xFFFFFFFF, 0xFFECECEE, 0xFF1FA463, 84f,
        "M22.018 13.298l-3.919 2.218-3.515-3.493 3.543-3.521 3.891 2.202a1.49 1.49 0 0 1 0 2.594zM1.337.924a1.486 1.486 0 0 0-.112.568v21.017c0 .217.045.419.124.6l11.155-11.087L1.337.924zm12.207 10.065l3.258-3.238L3.45.195a1.466 1.466 0 0 0-.946-.179l11.04 10.973zm0 2.067l-11 10.933c.298.036.612-.016.906-.183l13.324-7.54-3.23-3.21z")
    private val XBOX = Brand(0xFF25B825, 0xFF0B6E0B, 0xFFFFFFFF, 92f,
        "M4.102 21.033C6.211 22.881 8.977 24 12 24c3.026 0 5.789-1.119 7.902-2.967 1.877-1.912-4.316-8.709-7.902-11.417-3.582 2.708-9.779 9.505-7.898 11.417zm11.16-14.406c2.5 2.961 7.484 10.313 6.076 12.912C23.002 17.48 24 14.861 24 12.004c0-3.34-1.365-6.362-3.57-8.536 0 0-.027-.022-.082-.042-.063-.022-.152-.045-.281-.045-.592 0-1.985.434-4.805 3.246zM3.654 3.426c-.057.02-.082.041-.086.042C1.365 5.642 0 8.664 0 12.004c0 2.854.998 5.473 2.661 7.533-1.401-2.605 3.579-9.951 6.08-12.91-2.82-2.813-4.216-3.245-4.806-3.245-.131 0-.223.021-.281.046v-.002zM12 3.551S9.055 1.828 6.755 1.746c-.903-.033-1.454.295-1.521.339C7.379.646 9.659 0 11.984 0H12c2.334 0 4.605.646 6.766 2.085-.068-.046-.615-.372-1.52-.339C14.946 1.828 12 3.545 12 3.545v.006z")

    private val KODI = Brand(0xFF2FC1F2, 0xFF0E93C9, 0xFFFFFFFF, 88f,
        "M12.03.047c-.226 0-.452.107-.669.324-.922.922-1.842 1.845-2.763 2.768-.233.233-.455.48-.703.695-.31.267-.405.583-.399.988.02 1.399.008 2.799.008 4.198 0 1.453-.002 2.907 0 4.36 0 .11.002.223.03.327.087.337.303.393.546.15 1.31-1.31 2.618-2.622 3.928-3.933l4.449-4.453c.43-.431.43-.905 0-1.336L12.697.37c-.216-.217-.442-.324-.668-.324zm7.224 7.23c-.223 0-.445.104-.65.309L14.82 11.37c-.428.429-.427.895 0 1.322l3.76 3.766c.44.44.908.44 1.346.002 1.215-1.216 2.427-2.433 3.644-3.647.182-.18.353-.364.43-.615v-.33c-.077-.251-.246-.436-.428-.617-1.224-1.22-2.443-2.445-3.666-3.668-.205-.205-.429-.307-.652-.307zM4.18 7.611c-.086.014-.145.094-.207.157L.209 11.572c-.28.284-.278.677.004.96l2.043 2.046c.59.59 1.177 1.182 1.767 1.772.169.168.33.139.416-.084.044-.114.062-.242.063-.364.004-1.283.004-2.567.004-3.851h-.002V8.184c0-.085-.01-.169-.022-.252-.019-.135-.072-.258-.207-.309a.186.186 0 0 0-.095-.012zm7.908 6.838c-.224 0-.447.106-.656.315L7.66 18.537c-.433.434-.433.899.002 1.334 1.215 1.216 2.43 2.43 3.643 3.649.18.18.361.354.611.433h.33c.244-.069.423-.226.598-.402 1.222-1.23 2.45-2.453 3.676-3.68.43-.43.427-.905-.004-1.338l-3.772-3.773c-.208-.208-.432-.311-.656-.31z")

    private fun brand(pkg: String): Brand? = when (pkg) {
        "com.netflix.ninja", "com.netflix.mediaclient" -> NETFLIX
        "com.google.android.youtube.tv" -> YOUTUBE
        "com.spotify.tv.android" -> SPOTIFY
        "tv.twitch.android.app" -> TWITCH
        "com.surfshark.vpnclient.android" -> SURFSHARK
        "com.android.vending" -> PLAY
        "org.xbmc.kodi" -> KODI
        Xbox.PKG -> XBOX
        else -> null
    }

    /** An app's logo shape (24 x 24), or null. */
    fun shape(pkg: String): Path? = brand(pkg)?.let { PathParser.createPathFromPathData(it.path) }

    /** The app as a small round button, for the side menu. */
    fun round(pkg: String, px: Int): Bitmap? {
        val b = brand(pkg) ?: return null
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawCircle(px / 2f, px / 2f, px / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 0f, px.toFloat(), b.top.toInt(), b.bottom.toInt(), Shader.TileMode.CLAMP) })
        val s = px * 0.56f / 24f
        val path = PathParser.createPathFromPathData(b.path)
        path.transform(Matrix().apply { setScale(s, s); postTranslate((px - 24 * s) / 2f, (px - 24 * s) / 2f) })
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = b.ink.toInt() })
        return bmp
    }

    private val PRIME = setOf("com.amazon.amazonvideo.livingroom", "com.amazon.avod.thirdpartyclient")

    fun has(pkg: String) = brand(pkg) != null || pkg in PRIME

    /** The tile for [pkg], or null if we have no logo for it. */
    fun draw(c: Context, pkg: String, w: Int, h: Int): Bitmap? {
        if (pkg in PRIME) return prime(c, w, h)
        val b = brand(pkg) ?: return null
        return tile(w, h, b.top.toInt(), b.bottom.toInt()) { canvas, k ->
            val path = PathParser.createPathFromPathData(b.path)
            val s = b.size * k / 24f
            path.transform(Matrix().apply { setScale(s, s); postTranslate((w - 24 * s) / 2f, (h - 24 * s) / 2f) })
            canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = b.ink.toInt() })
        }
    }

    private fun prime(c: Context, w: Int, h: Int) = tile(w, h, 0xFF2EA3FF.toInt(), 0xFF0A64E8.toInt()) { canvas, k ->
        val p = words(c, 41f * k).apply { textAlign = Paint.Align.CENTER; letterSpacing = -0.04f; isFakeBoldText = true }
        canvas.drawText("prime", w / 2f, 58f * k, p)
        canvas.drawText("video", w / 2f, 95f * k, p)
        val smile = Path().apply { moveTo(85f * k, 111f * k); cubicTo(109f * k, 124f * k, 141f * k, 124f * k, 163f * k, 112f * k) }
        canvas.drawPath(smile, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 5f * k; strokeCap = Paint.Cap.ROUND })
    }

    /** Our own Watch: a play mark and its name, like the Apple TV app's tile. */
    fun watch(c: Context, w: Int, h: Int) = tile(w, h, 0xFF3A3A3D.toInt(), 0xFF0C0C0E.toInt()) { canvas, k ->
        val p = words(c, 45f * k).apply { letterSpacing = -0.03f }
        val name = p.measureText("Watch")
        val left = (w - (42f + 14f) * k - name) / 2f
        val play = PathParser.createPathFromPathData("M5 4.5v39a3 3 0 0 0 4.6 2.5l29-19.5a3 3 0 0 0 0-5L9.6 2A3 3 0 0 0 5 4.5z")
        play.transform(Matrix().apply { setScale(k, k); postTranslate(left, h / 2f - 24f * k) })
        canvas.drawPath(play, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        canvas.drawText("Watch", left + 56f * k, h / 2f - (p.ascent() + p.descent()) / 2f, p)
    }

    fun settings(c: Context, w: Int, h: Int) = tile(w, h, 0xFFA4A4AA.toInt(), 0xFF6F6F75.toInt()) { canvas, k ->
        val s = (86f * k).toInt()
        ContextCompat.getDrawable(c, R.drawable.ic_lucide_settings)?.mutate()?.apply {
            setTint(Color.WHITE)
            setBounds((w - s) / 2, (h - s) / 2, (w + s) / 2, (h + s) / 2)
            draw(canvas)
        }
    }

    private fun words(c: Context, size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = size; typeface = GlassUi.font(c, R.font.inter_semibold)
    }

    private fun tile(w: Int, h: Int, top: Int, bottom: Int, art: (Canvas, Float) -> Unit): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawPaint(Paint(Paint.DITHER_FLAG).apply { shader = LinearGradient(0f, 0f, 0f, h.toFloat(), top, bottom, Shader.TileMode.CLAMP) })
        art(canvas, h / 150f)
        rim(canvas, w, h)
        return bmp
    }

    /** Light catching the top edge of the tile, fading out by a third of the way down. */
    fun rim(canvas: Canvas, w: Int, h: Int) {
        val t = (h / 110f).coerceAtLeast(1f)
        val r = h * ROUND
        canvas.drawRoundRect(RectF(t / 2, t / 2, w - t / 2, h - t / 2), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = t
            shader = LinearGradient(0f, 0f, 0f, h * 0.4f, 0x40FFFFFF, 0x0FFFFFFF, Shader.TileMode.CLAMP)
        })
    }
}
