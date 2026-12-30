package com.morgan.minimallauncher

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.morgan.minimallauncher.GlassUi.dp

/**
 * Apple TV style alert: the screen behind blurred and dimmed, a dark glass card with
 * the film's own picture and logo (or a title), a message, an optional text field, and
 * a stack of rounded buttons, the one you're on solid white.
 */
class GlassDialog(private val context: Context) {

    enum class Style { NORMAL, BOLD, DESTRUCTIVE }

    private class Choice(val label: String, val style: Style, val checked: Boolean?, val dismiss: Boolean, val action: () -> Unit)

    private var title: String? = null
    private var message: String? = null
    private var inputHint: String? = null
    private var inputValue: String = ""
    private var inputSecret = false
    private var input: EditText? = null
    private val choices = mutableListOf<Choice>()
    private var scrollChoices = false
    private var focusIndex = 0

    private var image: android.graphics.Bitmap? = null

    private var film: Film? = null
    private var progress = -1f

    fun title(t: String) = apply { title = t }

    /** The film's picture and logo across the top, in place of a typed title, and how far through it you are (0 to 1). */
    internal fun picture(f: Film, progress: Float = -1f) = apply { film = f; this.progress = progress }

    /** A picture under the message (e.g. a QR code). */
    /** A picture on white, [side] dp square (a QR code). */
    fun image(b: android.graphics.Bitmap, side: Float = 170f) = apply { image = b; imageSide = side }
    private var imageSide = 170f
    fun message(m: String) = apply { message = m }

    /** Adds a text field; read it in a button action with [inputText]. */
    fun input(hint: String, value: String = "", secret: Boolean = false) = apply {
        inputHint = hint; inputValue = value; inputSecret = secret
    }

    /** For a sign-in: nothing can photograph the box or remember what's typed. [dots] hides the letters. */
    fun guarded(dots: Boolean = false, numbers: Boolean = false) = apply { guard = true; this.dots = dots; this.numbers = numbers }
    private var guard = false; private var dots = false; private var numbers = false
    fun flipDots() { input?.let { f -> dots = !dots; val at = f.selectionEnd; f.transformationMethod = if (dots) android.text.method.PasswordTransformationMethod.getInstance() else null; f.setSelection(at.coerceIn(0, f.text.length)) } }
    /** Exactly as typed, spaces and all (a password). */
    val inputRaw: String get() = input?.text?.toString().orEmpty()

    val inputText: String get() = input?.text?.toString()?.trim().orEmpty()

    fun button(label: String, style: Style = Style.NORMAL, action: () -> Unit = {}) = apply {
        choices += Choice(label, style, null, true, action)
    }

    /** A row with a checkmark that keeps the dialog open (for multi-select lists). */
    fun toggle(label: String, checked: Boolean, action: () -> Unit) = apply {
        choices += Choice(label, Style.NORMAL, checked, false, action)
    }

    /** Puts the buttons in a scrolling list (long lists). */
    fun scrolling() = apply { scrollChoices = true }

    fun focusButton(index: Int) = apply { focusIndex = index }

    fun show(): Dialog {
        val c = context
        val dialog = Dialog(c, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        // The page was closed while this was on its way ("Checking…", then Back): showing it would crash the launcher.
        (c as? android.app.Activity)?.let { if (it.isFinishing || it.isDestroyed) return dialog }

        val root = FrameLayout(c).apply { setBackgroundColor(0x99000000.toInt()); clipChildren = false }
        // Narrow like Apple's, unless there's a lot to read or type.
        val roomy = inputHint != null || (message?.length ?: 0) > 110 || choices.any { it.label.length > 34 }
        val width = dp(c, if (roomy) 430f else 340f)
        val panel = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassUi.sheet(c, ROUND)
            elevation = dp(c, 24f).toFloat()
            clipChildren = false; clipToPadding = false          // the button you're on may grow past its place
        }
        root.addView(panel, FrameLayout.LayoutParams(width, -2, Gravity.CENTER))
        if (film != null) panel.foreground = GlassUi.edge(c, ROUND)
        film?.let { panel.addView(header(it, width), LinearLayout.LayoutParams(-1, dp(c, PICTURE))) }
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false; clipToPadding = false
            setPadding(dp(c, 24f), dp(c, if (film != null) 4f else 24f), dp(c, 24f), dp(c, 24f))
        }
        panel.addView(card, LinearLayout.LayoutParams(-1, -2))

        title?.takeIf { film == null }?.let {
            card.addView(GlassUi.text(c, it, 18f, R.font.inter_semibold).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(-1, -2))
        }
        message?.let {
            val long = it.length > 280
            val text = GlassUi.text(c, it, if (long) 12f else 13f, R.font.inter_regular, 0x99FFFFFF.toInt()).apply {
                gravity = if (long) Gravity.START else Gravity.CENTER
                setLineSpacing(0f, 1.25f)
            }
            if (long) {
                // Long text scrolls; it can take remote focus so Up/Down scroll it.
                val scroll = ScrollView(c).apply {
                    isFocusable = true
                    isVerticalScrollBarEnabled = true
                    addView(text)
                }
                // Less room for the words when there are several buttons, so the card always fits on the screen.
                val textH = if (choices.size >= 4) 140f else if (choices.size == 3) 200f else 260f
                card.addView(scroll, LinearLayout.LayoutParams(-1, dp(c, textH)).apply { topMargin = dp(c, 12f) })
            } else {
                card.addView(text, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 8f) })
            }
        }

        if (progress >= 0f) {
            val line = FrameLayout(c).apply { background = GradientDrawable().apply { cornerRadius = dp(c, 2f).toFloat(); setColor(0x33FFFFFF) } }
            val done = (width - dp(c, 48f) - dp(c, 100f)) * progress.coerceIn(0f, 1f)
            line.addView(View(c).apply { background = GradientDrawable().apply { cornerRadius = dp(c, 2f).toFloat(); setColor(-1) } },
                FrameLayout.LayoutParams(done.toInt().coerceAtLeast(dp(c, 4f)), -1))
            card.addView(line, LinearLayout.LayoutParams(-1, dp(c, 3.5f)).apply { topMargin = dp(c, 11f); marginStart = dp(c, 50f); marginEnd = dp(c, 50f); bottomMargin = dp(c, 3f) })
        }

        image?.let { bmp ->
            val iv = android.widget.ImageView(c).apply {
                setImageBitmap(bmp)
                background = GradientDrawable().apply { cornerRadius = dp(c, 14f).toFloat(); setColor(Color.WHITE) }
                clipToOutline = true
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
                setPadding(dp(c, 8f), dp(c, 8f), dp(c, 8f), dp(c, 8f))
            }
            card.addView(iv, LinearLayout.LayoutParams(dp(c, imageSide), dp(c, imageSide)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(c, 16f)
            })
        }

        inputHint?.let { hint ->
            val field = EditText(c).apply {
                this.hint = hint
                setText(inputValue)
                setSelection(text.length)
                setTextColor(Color.WHITE)
                setHintTextColor(0x80FFFFFF.toInt())
                typeface = GlassUi.font(c, R.font.inter_regular)
                textSize = 15f
                setSingleLine(true)
                imeOptions = EditorInfo.IME_ACTION_DONE
                inputType = if (inputSecret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                if (guard) { imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING; if (numbers) inputType = InputType.TYPE_CLASS_NUMBER; if (dots) transformationMethod = android.text.method.PasswordTransformationMethod.getInstance() }
                typeface = GlassUi.font(c, R.font.inter_regular)              // (a password box switches to typewriter letters)
                setPadding(dp(c, 16f), dp(c, 12f), dp(c, 16f), dp(c, 12f))
                background = android.graphics.drawable.StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                        cornerRadius = dp(c, 14f).toFloat(); setColor(0x33FFFFFF); setStroke(dp(c, 2f), 0xE6FFFFFF.toInt())
                    })
                    addState(intArrayOf(), GradientDrawable().apply {
                        cornerRadius = dp(c, 14f).toFloat(); setColor(0x1AFFFFFF)
                    })
                }
            }
            input = field
            card.addView(field, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 18f) })
        }

        val buttons = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val buttonViews = mutableListOf<View>()
        for (choice in choices) {
            val row = makeButton(choice, dialog)
            buttonViews += row
            buttons.addView(row, LinearLayout.LayoutParams(-1, dp(c, HIGH)).apply { topMargin = dp(c, 8f) })
        }
        // A long list of choices scrolls instead of running off the screen.
        val scrolls = scrollChoices || choices.size > (if (film != null) 4 else 5) || (choices.size > 3 && (message?.length ?: 0) > 280)
        val buttonsContainer: View = if (scrolls) {
            ScrollView(c).apply {
                isVerticalScrollBarEnabled = false
                clipChildren = false
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_NEVER
                // The rest of the list stays inside the card, fading out at the edge where there's more.
                outlineProvider = android.view.ViewOutlineProvider.BOUNDS; clipToOutline = true
                isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(dp(c, 20f))
                // Room for the button you're on to grow. (Above and below it goes inside the list, or the fade stops short of the edge.)
                setPadding(dp(c, 10f), 0, dp(c, 10f), 0)
                buttons.setPadding(0, dp(c, 4f), 0, dp(c, 24f))
                addView(buttons)
            }
        } else buttons
        card.addView(buttonsContainer, LinearLayout.LayoutParams(-1,
            if (scrolls) minOf(dp(c, if ((message?.length ?: 0) > 280) 230f else if (film != null) 210f else 300f), choices.size * dp(c, HIGH + 8f) + dp(c, 28f)) else -2).apply {
            topMargin = dp(c, 14f)
            if (scrolls) { marginStart = -dp(c, 10f); marginEnd = -dp(c, 10f) }
        })

        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.2f)
            if (guard) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        // Enter on the text field moves to the first button.
        input?.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                buttonViews.firstOrNull()?.requestFocus(); true
            } else false
        }
        dialog.show()
        UiSounds.attach(dialog)
        (context as? android.app.Activity)?.let { a ->
            GlassUi.blurBehind(a, true)
            dialog.setOnDismissListener { GlassUi.blurBehind(a, false) }
        }
        // Glass transition: the card fades and settles into place.
        panel.alpha = 0f
        panel.scaleX = 0.94f
        panel.scaleY = 0.94f
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260)
            .setInterpolator(android.view.animation.DecelerateInterpolator(2f)).start()
        (input ?: buttonViews.getOrNull(focusIndex) ?: buttonViews.firstOrNull())?.requestFocus()
        return dialog
    }

    /** The film's picture, melting into the glass, with its logo (or its name) low in the middle. */
    private fun header(f: Film, width: Int): View {
        val c = context
        val d = c.resources.displayMetrics.density
        val h = dp(c, PICTURE)
        val box = FrameLayout(c)
        val name = GlassUi.text(c, title ?: f.name, 20f, R.font.inter_semibold).apply { gravity = Gravity.CENTER; maxLines = 2; alpha = 0f }
        val art = android.widget.ImageView(c).apply { alpha = 0f }
        box.addView(art, FrameLayout.LayoutParams(-1, -1))
        box.addView(name, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(c, 24f), 0, dp(c, 24f), dp(c, 6f)) })
        val app = c.applicationContext
        Bg.run {
            val pic = try { paintHeader(app, f, width, h, d) } catch (e: Throwable) { null }
            val logo = try { HeroArt.logo(app, f.imdb, 190f * d, 58f * d) } catch (e: Throwable) { null }
            box.post {
                if (pic != null) { art.setImageBitmap(pic); art.animate().alpha(1f).setDuration(220).start() }
                if (logo != null) {
                    val v = android.widget.ImageView(c).apply { setImageBitmap(logo); contentDescription = name.text; alpha = 0f }
                    box.addView(v, FrameLayout.LayoutParams(logo.width, logo.height, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(c, 6f) })
                    v.animate().alpha(1f).setDuration(220).start()
                } else name.animate().alpha(1f).setDuration(220).start()
            }
        }
        return box
    }

    private fun paintHeader(c: Context, f: Film, w: Int, h: Int, d: Float): android.graphics.Bitmap? {
        val art = listOfNotNull(HeroArt.artUrl(f.imdb), f.wide, f.tall).distinct().firstNotNullOfOrNull { TileArt.open(c, it, w) } ?: return null
        val out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        // Rounded at the top like the card (the rounding at the bottom is off the edge of the picture).
        val r = ROUND * d
        canvas.clipPath(android.graphics.Path().apply { addRoundRect(android.graphics.RectF(0f, 0f, w.toFloat(), h + r * 2), r, r, android.graphics.Path.Direction.CW) })
        TileArt.fill(canvas, art, w, h, 0.25f)
        art.recycle()
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), android.graphics.Paint(android.graphics.Paint.DITHER_FLAG).apply {
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
            shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(0xF2000000.toInt(), 0xE6000000.toInt(), 0x59000000, 0),
                floatArrayOf(0f, 0.35f, 0.75f, 1f), android.graphics.Shader.TileMode.CLAMP)
        })
        return out
    }

    companion object {
        private const val ROUND = 28f
        private const val PICTURE = 168f
        private const val HIGH = 42f

        /** "1 hr 20 min", "45 min". */
        internal fun length(seconds: Int): String {
            val m = Math.round(seconds / 60f).coerceAtLeast(1)
            return listOfNotNull((m / 60).takeIf { it > 0 }?.let { "$it hr" }, (m % 60).takeIf { it > 0 }?.let { "$it min" }).joinToString(" ")
        }

        /** "1 hr 20 min in · 56 min left" (just the first half when the length isn't known). */
        internal fun soFar(at: Int, whole: Int) = length(at) + " in" + if (whole > at + 60) "  ·  ${length(whole - at)} left" else ""
    }

    private fun makeButton(choice: Choice, dialog: Dialog): View {
        val c = context
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GlassUi.rowBackground(c, HIGH / 2, 0x1CFFFFFF)
            setPadding(dp(c, 18f), 0, dp(c, 18f), 0)
            isFocusable = true
            isClickable = true
        }
        val idle = if (choice.style == Style.DESTRUCTIVE) GlassUi.RED else GlassUi.WHITE
        val onFocus = if (choice.style == Style.DESTRUCTIVE) GlassUi.RED else GlassUi.INK
        val font = if (choice.style == Style.BOLD) R.font.inter_semibold else R.font.inter_medium
        val label = GlassUi.rowText(c, choice.label, 14.5f, font, GlassUi.primaryText(onFocus, idle)).apply {
            gravity = if (choice.checked == null) Gravity.CENTER else Gravity.START
        }
        row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        var check: TextView? = null
        if (choice.checked != null) {
            check = GlassUi.rowText(c, if (choice.checked) "✓" else "", 16f, R.font.inter_semibold, GlassUi.primaryText())
            row.addView(check, LinearLayout.LayoutParams(-2, -2))
        }
        GlassUi.focusLift(row, 1.045f)
        row.setOnClickListener {
            if (choice.dismiss) dialog.dismiss()
            choice.action()
            check?.let { it.text = if (it.text.isEmpty()) "✓" else "" }
        }
        return row
    }
}
