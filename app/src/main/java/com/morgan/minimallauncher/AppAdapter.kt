package com.morgan.minimallauncher

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.morgan.minimallauncher.GlassUi.dp

/**
 * tvOS-style app grid: landscape glass tiles using each app's 16:9 TV
 * banner (or its icon on a glass tile), with the name underneath; the
 * focused tile grows and its name brightens.
 */
class AppAdapter(
    private val apps: List<AppEntry>,
    private val onLaunch: (AppEntry, android.view.View) -> Unit,
    private val onMenu: ((AppEntry, android.view.View) -> Unit)? = null,
) : RecyclerView.Adapter<AppAdapter.Holder>() {

    class Holder(val root: LinearLayout, val tile: FrameLayout, val image: ImageView, val label: TextView) :
        RecyclerView.ViewHolder(root) { var pkg = "" }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val c = parent.context
        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = RecyclerView.LayoutParams(-1, -2)
            setPadding(0, dp(c, 10f), 0, dp(c, 10f))
            clipChildren = false
            clipToPadding = false
            isFocusable = true
            isClickable = true
        }
        val tile = FrameLayout(c).apply {
            background = GradientDrawable().apply { cornerRadius = dp(c, 14f).toFloat(); setColor(0xFF26252A.toInt()) }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: android.view.View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(c, 14f).toFloat())
                }
            }
            clipToOutline = true
            isDuplicateParentStateEnabled = true
            foreground = android.graphics.drawable.StateListDrawable().apply {
                // Focused: a soft top sheen and thin bright edge (tvOS), not a thick outline.
                // Matte, like tvOS: focus is shown by the lift, not an outline.
            }
        }
        val image = ImageView(c)
        tile.addView(image, FrameLayout.LayoutParams(-1, -1))
        root.addView(tile, LinearLayout.LayoutParams(dp(c, 150f), dp(c, 84f)))
        val label = GlassUi.rowText(c, "", 12f, R.font.inter_medium, GlassUi.primaryText(GlassUi.WHITE, 0x99FFFFFF.toInt())).apply {
            gravity = Gravity.CENTER
        }
        root.addView(label, LinearLayout.LayoutParams(dp(c, 150f), -2).apply { topMargin = dp(c, 8f) })
        root.setOnFocusChangeListener { _, has ->
            val ease = android.view.animation.DecelerateInterpolator(2f)
            GlassUi.spotlight(tile, has)
            Motion.spring(tile, if (has) 1.07f else 1f, if (has) dp(c, 12f).toFloat() else 0f)
            label.animate().translationY(if (has) dp(c, 4f).toFloat() else 0f).setInterpolator(ease).setDuration(220).start()
        }
        return Holder(root, tile, image, label)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = apps[position]
        val c = holder.root.context
        holder.pkg = app.packageName
        // Big pictures out of other apps: read once, off the main thread, so scrolling never catches.
        if (app.packageName in banners) picture(holder, app, banners[app.packageName]?.newDrawable(c.resources))
        else {
            holder.image.setImageDrawable(null)
            val pm = c.applicationContext.packageManager
            Bg.run {
                val b = try { pm.getApplicationBanner(app.packageName) ?: app.launchIntent?.let { pm.getActivityBanner(it) } } catch (e: Exception) { null }
                b?.constantState?.let { (it.newDrawable() as? android.graphics.drawable.BitmapDrawable)?.bitmap?.prepareToDraw() }
                holder.root.post { banners[app.packageName] = b?.constantState; if (holder.pkg == app.packageName) picture(holder, app, b) }
            }
        }
        holder.label.text = app.label
        holder.root.contentDescription = "Open ${app.label}"
        holder.root.setOnClickListener { onLaunch(app, holder.tile) }
        holder.root.setOnLongClickListener { onMenu?.invoke(app, holder.tile); onMenu != null }
    }

    /** null: this app has none. */
    private val banners = HashMap<String, android.graphics.drawable.Drawable.ConstantState?>()

    private fun picture(holder: Holder, app: AppEntry, banner: android.graphics.drawable.Drawable?) {
        val c = holder.root.context
        if (banner != null) {
            holder.image.scaleType = ImageView.ScaleType.CENTER_CROP
            holder.image.setPadding(0, 0, 0, 0)
            holder.image.setImageDrawable(banner)
        } else if (BrandTiles.has(app.packageName)) {
            // No TV banner of its own (the Xbox): the same tile it wears on the home screen.
            holder.image.scaleType = ImageView.ScaleType.FIT_XY
            holder.image.setPadding(0, 0, 0, 0)
            holder.image.setImageBitmap(BrandTiles.draw(c, app.packageName, dp(c, 150f), dp(c, 84f)))
        } else {
            // No TV banner: the app's icon as a rounded square on the glass tile.
            holder.image.scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = dp(c, 18f)
            holder.image.setPadding(pad, pad, pad, pad)
            holder.image.setImageBitmap(TileRenderer.forApp(app, dp(c, 48f)))
        }
    }

    override fun getItemCount() = apps.size
}
