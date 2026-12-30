package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat

/**
 * Shared look for the Apple-TV-style screens: a blurred copy of the
 * current wallpaper behind everything, "liquid glass" panels (translucent
 * fill, bright top edge), and tvOS-style rows that turn white with dark
 * text when focused with the remote.
 */
object GlassUi {

    const val WHITE = 0xFFFFFFFF.toInt()
    const val INK = 0xFF1C1C1E.toInt()           // text on a focused (white) row
    const val SECONDARY = 0x99FFFFFF.toInt()      // values, footnotes
    const val SECONDARY_ON_WHITE = 0xFF6E6E73.toInt()
    const val RED = 0xFFFF453A.toInt()

    fun dp(c: Context, v: Float): Int = (v * c.resources.displayMetrics.density + 0.5f).toInt()

    fun font(c: Context, res: Int): Typeface? = ResourcesCompat.getFont(c, res)

    private var backdropFor: Any? = null
    private var backdropBmp: android.graphics.Bitmap? = null

    /** The small copy of the current wallpaper used behind glass screens, decoded once per photo. */
    private fun backdropBitmap(c: Context): android.graphics.Bitmap? {
        val p = WallpaperRotator.current
        if (p == backdropFor) return backdropBmp
        // Decoding small and scaling up already softens it; RenderEffect (Android 12+) adds a proper blur on top.
        val small = BitmapFactory.Options().apply { inSampleSize = 8 }
        val bmp = try {
            when (p) {
                is WallpaperLibrary.Photo.Bundled -> BitmapFactory.decodeResource(c.resources, p.res, small)
                is WallpaperLibrary.Photo.Local -> WallpaperLibrary.decodeFile(p.file, 240)
                is WallpaperLibrary.Photo.Online -> WallpaperLibrary.hdFile(c, p).takeIf { it.exists() }?.let { WallpaperLibrary.decodeFile(it, 240) }
            }
        } catch (e: Exception) { null }
        backdropFor = p; backdropBmp = bmp
        return bmp
    }

    /** Full-screen blurred, darkened wallpaper behind a screen's content. */
    fun installBackdrop(root: ViewGroup) {
        val c = root.context
        val image = ImageView(c).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(backdropBitmap(c))
            if (Build.VERSION.SDK_INT >= 31) {
                setRenderEffect(RenderEffect.createBlurEffect(dp(c, 18f).toFloat(), dp(c, 18f).toFloat(), Shader.TileMode.CLAMP))
            }
            scaleX = 1.1f
            scaleY = 1.1f
        }
        val dim = View(c).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x8C000000.toInt(), 0x66000000, 0x99000000.toInt())
            )
        }
        root.addView(image, 0, FrameLayout.LayoutParams(-1, -1))
        root.addView(dim, 1, FrameLayout.LayoutParams(-1, -1))
    }

    /**
     * Dark glass, like Apple TV's: see-through, a shade lighter at the top, one fine line of light round the edge, drawn in
     * one pass so it stays smooth on TV hardware. [fillAlpha]: how solid (more over moving pictures, less over a still one).
     */
    fun panel(c: Context, radiusDp: Float, fillAlpha: Int = 0x24): Drawable =
        // Reduce Transparency: solid dark panels instead of see-through glass (easier to read over busy pictures).
        if (solidPanels(c)) GradientDrawable().apply {
            cornerRadius = dp(c, radiusDp).toFloat(); setColor(0xF2242428.toInt()); setStroke(dp(c, 1f), 0x40FFFFFF)
        } else LiquidGlass(dp(c, radiusDp).toFloat(), fillAlpha, maxOf(1f, 0.75f * c.resources.displayMetrics.density))

    class LiquidGlass(private val r: Float, private val fillAlpha: Int, private val rim: Float) : Drawable() {
        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val edge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE }
        private val box = android.graphics.RectF()
        private var alphaMul = 255

        override fun onBoundsChange(b: android.graphics.Rect) {
            val solid = glassAlpha(fillAlpha) shl 24
            fill.shader = android.graphics.LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(), solid or 0x2B2C31, solid or 0x1A1A1E, Shader.TileMode.CLAMP)
            edge.strokeWidth = rim
            edge.shader = android.graphics.LinearGradient(0f, b.top.toFloat(), 0f, b.bottom.toFloat(), 0x38FFFFFF, 0x17FFFFFF, Shader.TileMode.CLAMP)
        }

        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            box.set(b.left + rim / 2, b.top + rim / 2, b.right - rim / 2, b.bottom - rim / 2)
            fill.alpha = alphaMul; edge.alpha = alphaMul
            canvas.drawRoundRect(box, r, r, fill)
            if (r > 0f) canvas.drawRoundRect(box, r, r, edge)
        }

        override fun getOutline(outline: android.graphics.Outline) { outline.setRoundRect(bounds, r) }
        override fun setAlpha(a: Int) { alphaMul = a; invalidateSelf() }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { fill.colorFilter = cf; invalidateSelf() }
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    /** How solid the dark glass is for a panel asked for at [fillAlpha]. */
    internal fun glassAlpha(fillAlpha: Int) = (0x70 + fillAlpha * 6 / 5).coerceIn(0x70, 0xEB)

    /** The thing that's chosen in a list, when the highlight is somewhere else: a soft lighter patch. */
    fun chosen(c: Context, radiusDp: Float): Drawable = GradientDrawable().apply { cornerRadius = dp(c, radiusDp).toFloat(); setColor(0x2BFFFFFF) }

    /** The dark glass of pop-ups and menus: nearly solid, a shade lighter at the top, one fine line of light round the edge. */
    fun sheet(c: Context, radiusDp: Float): Drawable = android.graphics.drawable.LayerDrawable(arrayOf(
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xF229292D.toInt(), 0xF2161618.toInt())).apply { cornerRadius = dp(c, radiusDp).toFloat() },
        edge(c, radiusDp)))

    /** Just the line of light, to go over a picture that fills the top of a [sheet]. */
    fun edge(c: Context, radiusDp: Float): Drawable =
        GradientDrawable().apply { cornerRadius = dp(c, radiusDp).toFloat(); setColor(0); setStroke(maxOf(1, dp(c, 0.75f)), 0x2BFFFFFF) }

    /** Row background: invisible normally, solid white when focused (tvOS style). */
    fun rowBackground(c: Context, radiusDp: Float = 14f, idleColor: Int = 0x00FFFFFF): Drawable {
        val r = dp(c, radiusDp).toFloat()
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused),
                GradientDrawable().apply { cornerRadius = r; setColor(0xF7FFFFFF.toInt()) })
            addState(intArrayOf(android.R.attr.state_pressed),
                GradientDrawable().apply { cornerRadius = r; setColor(0xE6FFFFFF.toInt()) })
            addState(intArrayOf(), GradientDrawable().apply { cornerRadius = r; setColor(idleColor) })
        }
    }

    fun primaryText(onFocus: Int = INK, idle: Int = WHITE) = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed), intArrayOf()),
        intArrayOf(onFocus, onFocus, idle)
    )

    fun secondaryText() = primaryText(SECONDARY_ON_WHITE, SECONDARY)

    // ---------- Accessibility (Settings, per profile - like Apple TV's) ----------

    fun boldText(c: Context) = Prefs.bool(c, ProfileManager.scope(c, "a11y_bold"), false)
    fun largerText(c: Context) = Prefs.bool(c, ProfileManager.scope(c, "a11y_large"), false)
    fun solidPanels(c: Context) = Prefs.bool(c, ProfileManager.scope(c, "a11y_solid"), false)

    fun text(c: Context, value: CharSequence, sizeDp: Float, fontRes: Int, color: Int = WHITE) = TextView(c).apply {
        text = value
        // Bold Text: each weight one step heavier (the heaviest gets a touch more on top).
        val bold = boldText(c)
        val res = if (!bold) fontRes else when (fontRes) {
            R.font.inter_regular -> R.font.inter_medium
            R.font.inter_medium -> R.font.inter_semibold
            else -> fontRes
        }
        typeface = font(c, res)
        if (bold && fontRes == R.font.inter_semibold) paint.isFakeBoldText = true
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp * if (largerText(c)) 1.15f else 1f)
        setTextColor(color)
        includeFontPadding = false
    }

    /** Text that follows its parent row's focus (white normally, dark on the white row). */
    fun rowText(c: Context, value: CharSequence, sizeDp: Float, fontRes: Int, colors: ColorStateList) =
        text(c, value, sizeDp, fontRes).apply {
            setTextColor(colors)
            isDuplicateParentStateEnabled = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    /**
     * Gentle grow on focus. No elevation: a shadow under a white row on
     * glass shows up as a dark band, especially while the list scrolls.
     */
    fun focusLift(view: View, scale: Float = 1.03f) {
        view.setOnFocusChangeListener { v, has ->
            // Rows on glass: grow only (a shadow under a white row reads as a dark band).
            Motion.spring(v, if (has) scale else 1f)
        }
    }

    /** A short glass banner at the top of the screen, instead of a grey toast. */
    fun toast(activity: Activity, message: String) {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val c = activity
        // One message at a time: a new one replaces the last (they used to pile up on top of each other).
        (content.getTag(R.id.toast) as? View)?.let { old -> old.animate().cancel(); content.removeView(old) }
        val banner = text(c, message, 14f, R.font.inter_medium).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            // Kept to the middle half of the screen: long messages wrap onto a second line instead of running off,
            // and never reach the corners (the player's Subtitles · Audio · Sound pill sits top right).
            maxWidth = (c.resources.displayMetrics.widthPixels * 0.48f).toInt()
            setPadding(dp(c, 22f), dp(c, 12f), dp(c, 22f), dp(c, 12f))
            background = LayerDrawable(arrayOf(ColorDrawable(0), panel(c, 22f, 0x40)))
            alpha = 0f
            translationY = -dp(c, 20f).toFloat()
            elevation = dp(c, 24f).toFloat()
        }
        content.setTag(R.id.toast, banner)
        content.addView(banner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(c, 28f)
        })
        banner.animate().alpha(1f).translationY(0f).setDuration(220).withEndAction {
            banner.animate().alpha(0f).setStartDelay(2600).setDuration(300).withEndAction {
                content.removeView(banner)
                if (content.getTag(R.id.toast) === banner) content.setTag(R.id.toast, null)
            }.start()
        }.start()
    }

    /**
     * Glass transition: the screen behind a panel or dialog softly blurs
     * and dims as it opens, and clears again when it closes (Android 12+;
     * just dims on older versions).
     */
    private val blurs = java.util.WeakHashMap<Activity, Int>()
    fun blurBehind(activity: Activity, on: Boolean) {
        // Counted: when one pop-up leads to another, the first one's goodbye arrives after the second one's hello.
        val n = ((blurs[activity] ?: 0) + if (on) 1 else -1).coerceAtLeast(0)
        blurs[activity] = n
        if (on && n > 1 || !on && n > 0) return
        val content = activity.findViewById<ViewGroup>(android.R.id.content)?.getChildAt(0) ?: return
        // Applied once (re-blurring the whole screen every animation frame drops frames
        // on TV hardware); the dialog's own fade in/out provides the transition.
        if (Build.VERSION.SDK_INT >= 31) {
            val r = dp(activity, 14f).toFloat()
            content.setRenderEffect(if (on) RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP) else null)
        }
    }

    /**
     * Focus shadow: a soft, neutral drop shadow under the lifted item
     * (tvOS style - matte, no glow).
     */
    fun spotlight(view: View, on: Boolean) {
        if (Build.VERSION.SDK_INT >= 28) {
            // Shadows are off everywhere: they bleed through translucent glass as a pale offset shape.
            view.outlineSpotShadowColor = 0x00000000
            view.outlineAmbientShadowColor = 0x00000000
        }
    }

    /** Roboto Flex with custom weight/width - SF-like display numerals. */
    fun flex(view: TextView, weight: Int, width: Int = 90) {
        view.typeface = font(view.context, R.font.roboto_flex)
        view.setFontVariationSettings("'wght' $weight, 'wdth' $width, 'opsz' 72")
    }
}
