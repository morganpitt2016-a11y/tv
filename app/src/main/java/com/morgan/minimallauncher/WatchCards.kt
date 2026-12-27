package com.morgan.minimallauncher

import com.morgan.minimallauncher.WatchActivity.Holder
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.animation.ValueAnimator
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.morgan.minimallauncher.GlassUi.dp
import java.util.Date

// Part of the Watch screen (WatchActivity), kept in its own file to keep each piece small.

internal fun WatchActivity.card(parent: ViewGroup, w: Float, h: Float, gap: Float = 14f): Holder {
    val c = parent.context
    val root = FrameLayout(c).apply {
        layoutParams = RecyclerView.LayoutParams(dp(c, w), dp(c, h)).apply { marginEnd = dp(c, gap) }
        background = GradientDrawable().apply { cornerRadius = dp(c, 10f).toFloat(); setColor(0xFF1E1D22.toInt()) }
        clipToOutline = true
        outlineProvider = ViewOutlineProvider.BACKGROUND
        foreground = ContextCompat.getDrawable(c, R.drawable.tile_bezel)
        isFocusable = true; isClickable = true
    }
    val label = GlassUi.text(c, "", 11f, R.font.inter_medium, 0xB3FFFFFF.toInt()).apply {
        gravity = Gravity.CENTER; setPadding(dp(c, 8f), 0, dp(c, 8f), 0); maxLines = 3
    }
    root.addView(label, FrameLayout.LayoutParams(-1, -1))
    val image = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
    root.addView(image, FrameLayout.LayoutParams(-1, -1))
    return Holder(root, image, label)
}

/** A tall poster. */
internal fun WatchActivity.posterCard(parent: ViewGroup): Holder = card(parent, 104f, 156f)

/** 16:9 picture card with title, channel/time and a progress line. */
internal fun WatchActivity.wideCard(parent: ViewGroup): Holder {
    val base = card(parent, 200f, 112f)
    val c = parent.context
    base.root.addView(View(c).apply {
        background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xE6000000.toInt(), 0x00000000))
    }, FrameLayout.LayoutParams(-1, dp(c, 70f), Gravity.BOTTOM))
    val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    val title = GlassUi.text(c, "", 12.5f, R.font.inter_semibold).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    val sub = GlassUi.text(c, "", 10f, R.font.inter_medium, 0xCCFFFFFF.toInt()).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    col.addView(title); col.addView(sub, lp(2f))
    base.root.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(c, 10f), 0, dp(c, 10f), dp(c, 9f)) })
    val bar = View(c).apply { setBackgroundColor(0xE6FFFFFF.toInt()) }
    base.root.addView(bar, FrameLayout.LayoutParams(0, dp(c, 3f), Gravity.BOTTOM))
    base.label.visibility = View.GONE
    return Holder(base.root, base.image, title, sub, bar)
}

internal fun WatchActivity.badgeFor(t: WatchCatalog.Title): String? {
    val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
    return when {
        t.type == "SHOW" && ResumeStore.all(this).any { it.series == t.name && it.posSec == 0 && System.currentTimeMillis() - it.at < 7 * 86_400_000L } -> "New Episode"
        t.year >= year -> if (t.type == "SHOW") "New Series" else "New"
        (t.imdb ?: 0.0) >= 8.3 -> "Acclaimed"
        else -> null
    }
}

/** What it comes in, once we know: 4K, Atmos, Dolby. */
internal fun WatchActivity.avLabel(name: String): String? = AvBadges.get(this, name)?.let { a ->
    listOfNotNull(
        "4K".takeIf { a.height >= 1800 },
        when { a.atmos -> "Atmos"; a.audio in setOf("eac3", "ac3", "truehd") -> "Dolby"; else -> null },
    ).joinToString("  ").ifEmpty { null }
}

/** A poster on a film's own page ("More Like This"). */
internal fun WatchActivity.bindTitle(h: Holder, t: WatchCatalog.Title) {
    h.label.text = t.name
    h.root.contentDescription = t.name
    ImageLoader.load(h.image, t.poster)
    h.root.setOnClickListener { openDetail(t, h.root) }
    h.root.setOnFocusChangeListener { v, has -> Motion.focus(v, has, 1.1f, 14f) }
}

internal fun WatchActivity.focusEffect(v: View, onFocus: () -> Unit) {
    Motion.focusable(v, 1.1f, 14f, onFocus)
}
