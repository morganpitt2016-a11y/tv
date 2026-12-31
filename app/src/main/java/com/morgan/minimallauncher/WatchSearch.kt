package com.morgan.minimallauncher

import com.morgan.minimallauncher.WatchActivity.CardAdapter
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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

internal fun WatchActivity.recentKey() = ProfileManager.scope(this, "recent_searches")

internal fun WatchActivity.recentSearches() = Prefs.string(this, recentKey())?.split("\n")?.filter { it.isNotBlank() }.orEmpty()

internal fun WatchActivity.rememberSearch(q: String) = Prefs.setString(this, recentKey(), (listOf(q) + recentSearches().filterNot { it.equals(q, true) }).take(8).joinToString("\n"))

/** Where the first row starts under the keys. */
internal const val SEARCH_ROWS = 190f

internal fun WatchActivity.showSearchBar(focus: Boolean) {
    val c = this
    if (searchBar == null) LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL; alpha = 0f; clipChildren = false; clipToPadding = false          // layoutPage fades it in on the Search page
        // What you've typed, big. OK on it opens the TV's own keyboard (for typing on a phone).
        val field = android.widget.EditText(c).apply {
            hint = "Films, Shows, People and Channels"
            setTextColor(0xFFFFFFFF.toInt()); setHintTextColor(0x66FFFFFF); setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 27f)
            typeface = GlassUi.font(c, R.font.inter_semibold); letterSpacing = -0.02f; includeFontPadding = false
            setSingleLine(true)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(c, 14f), 0, dp(c, 14f), 0)
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = dp(c, 14f).toFloat(); setColor(0x24FFFFFF) })
                addState(intArrayOf(), GradientDrawable().apply { setColor(0) })
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    if (settingSearch) return
                    handler.removeCallbacks(typedSearch)
                    if (e.isNullOrBlank()) { if (lastSearch != null) { lastSearch = null; searchHome() } }
                    else handler.postDelayed(typedSearch, 420)          // results as you type
                }
            })
            setOnEditorActionListener { v, _, _ ->
                val q = v.text.toString().trim()
                if (q.isNotBlank()) { handler.removeCallbacks(typedSearch); rememberSearch(q); search(q) }
                (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                true
            }
        }
        searchField = field
        addView(field, LinearLayout.LayoutParams(-1, dp(c, 42f)).apply { marginStart = -dp(c, 14f) })
        val keys = SearchKeys(c,
            type = { ch -> field.text.append(if (field.text.isEmpty() || field.text.endsWith(" ")) ch.uppercase() else ch); field.setSelection(field.text.length) },
            delete = { if (field.text.isNotEmpty()) field.text.delete(field.text.length - 1, field.text.length) },
            clear = { field.text.clear() },
            speak = { Bg.run { Xtream.warmSounds(applicationContext) }; VoiceActivity.listen(c, "Say a film, show, person or channel") { said -> if (!said.isNullOrBlank() && !isDestroyed) searchSaid(said) } })
        searchKeys = keys
        addView(keys, LinearLayout.LayoutParams(-1, dp(c, 46f)).apply { topMargin = dp(c, 9f) })
        root.addView(this, FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(c, SIDE), dp(c, 76f), dp(c, SIDE), 0) })
        searchBar = this
    }
    if (focus && heroCollapsed) setHeroCollapsed(false)
    layoutPage(220)
    if (focus) searchKeys?.focusKeys()
}

/** Out loud: the title as it's written ("Twelve Strong" is 12 Strong), and straight onto what it found. */
private fun WatchActivity.searchSaid(said: String) {
    val q = SpokenWords.tidy(said)
    val figures = SpokenWords.figures(q)
    if (!Xtream.isSetUp(this)) { search(q); return }
    val app = applicationContext
    Bg.run {
        fun begins(s: String, name: String) = TextMatch.vodKey(name).removePrefix("the ").startsWith(TextMatch.vodKey(s).removePrefix("the "))
        // "Fishing" is in several names as it's written: no need to go by the sound of every title.
        val heard = try { if (q.length >= 5 && Xtream.several(app, q)) emptyList() else Xtream.heard(app, q) } catch (e: Exception) { emptyList() }
        val first = heard.firstOrNull()
        val best = when {
            first == null || begins(q, first.name) -> q
            figures != null && begins(figures, first.name) -> figures
            Xtream.certain(heard) -> first.name.replace(Regex("\\s*[(\\[](19|20)\\d\\d[)\\]]"), "")
            else -> q
        }
        runOnUiThread { if (!isDestroyed) search(best) }
    }
}

/** The remote's arrows on what you've typed and the keys. True = dealt with. */
internal fun WatchActivity.searchKey(e: KeyEvent, f: View, intoRows: () -> Unit): Boolean {
    val field = searchField ?: return false
    val keys = searchKeys ?: return false
    val onField = f === field
    when (e.keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            if (onField && field.selectionStart > 0) return false            // moves the cursor
            if ((onField || !keys.move(-1)) && e.repeatCount == 0) openSidebar()
        }
        KeyEvent.KEYCODE_DPAD_RIGHT -> if (onField) return field.selectionEnd >= field.text.length else keys.move(1)
        KeyEvent.KEYCODE_DPAD_UP -> if (onField) pill.requestFocus() else field.requestFocus()
        KeyEvent.KEYCODE_DPAD_DOWN -> if (onField) keys.focusKeys() else intoRows()
        else -> return !onField && keys.typed(e)
    }
    return true
}

internal fun WatchActivity.showRecentSearches() {
    val recent = recentSearches()
    if (recent.isEmpty()) return
    val c = this
    val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; tag = "recent"; clipChildren = false; clipToPadding = false }
    box.addView(GlassUi.text(c, "Recent Searches", 15f, R.font.inter_semibold, 0xB8FFFFFF.toInt()), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, SIDE); topMargin = dp(c, 10f) })
    val pills = LinearLayout(c).apply { setPadding(dp(c, SIDE), dp(c, 10f), dp(c, SIDE), dp(c, 6f)); clipChildren = false; clipToPadding = false }
    for (q in recent) pills.addView(pillButton(q) { search(q) }, LinearLayout.LayoutParams(-2, dp(c, 34f)).apply { marginEnd = dp(c, 10f) })
    box.addView(android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; addView(pills) })
    rows.addView(box)
}

/** Nothing typed yet: what you looked for lately, every kind of film and show, and what's popular. */
internal fun WatchActivity.searchHome() {
    freshRows()
    val token = newBuild()
    showRecentSearches()
    if (Kids.isOn(this)) { for ((key, name, load) in categoryLoads("MOVIE").take(3)) titleRow(token, key, name, quietFail = true, load = load); return }
    val browse = row("browse", "Browse", height = TILE_ROW - 24f)
    browse.list.adapter = CardAdapter(allGenres, { p -> filmTile(p) }) { h, (code, name) -> bindKind(h as TileHolder, code, name) }
    rows.addView(browse.view)
    titleRow(token, "trend", "Trending", quietFail = true) { done -> WatchCatalog.titles(this, sort = "TRENDING", packages = shorts(), first = 30, done = done) }
}

/** The picture for each kind, so no two share one. */
private val kindArt = java.util.concurrent.ConcurrentHashMap<String, String>()

/** "Comedy" over a still from a popular comedy; OK opens everything of that kind. */
private fun WatchActivity.bindKind(h: TileHolder, code: String, name: String) {
    h.label.text = ""; h.about.text = ""
    h.root.contentDescription = name
    h.tile.want = "find|$code"; h.tile.show(null, false)
    fun dress() { if (h.root.contentDescription == name) TileArt.kind(h.tile, name, kindArt[code]) }
    if (kindArt.containsKey(code)) dress()
    else WatchCatalog.titles(this, packages = shorts(), genres = listOf(code), first = 14) { l ->
        l?.mapNotNull { it.backdrop }?.let { pics -> (pics.firstOrNull { it !in kindArt.values } ?: pics.firstOrNull())?.let { kindArt.putIfAbsent(code, it) } }
        if (!isDestroyed) dress()
    }
    h.root.setOnClickListener { openCollection(name, catalogue(shorts(), genre = code)) }
    h.root.setOnLongClickListener(null)
    tileFocus(h) {}
}

// ---------- Search ----------

/** OK on Search: straight onto the letters (results appear as you type). */
internal fun WatchActivity.askSearch() { showSearchTab(); if (detail == null) setHeroImage(null); showSearchBar(focus = true) }

internal fun WatchActivity.search(query: String, focusResults: Boolean = true) {
    lastSearch = query
    if (focusResults) rememberSearch(query)
    showSearchBar(focus = false)
    searchField?.let { f -> if (f.text.toString().trim() != query) { settingSearch = true; f.setText(query); f.setSelection(query.length); settingSearch = false } }
    if (detail != null) closeDetail()
    tab = "search"
    freshRows()
    scroll.scrollTo(0, 0)
    val token = newBuild()
    showPlainHero("SEARCH", "“$query”", "")
    dodgySearchRows(token, query)
    titleRow(token, "results", if (Xtream.isSetUp(this)) "On Your Other Apps" else "Films & Shows") { done ->
        WatchCatalog.titles(this, search = query, first = 30) { l -> done(if (Kids.isOn(this)) l?.filter { t -> t.genres.any { g -> Kids.isKidsCategory(g) } } else l) }
    }
    LiveGuide.load(this) { channels ->
        if (token != buildToken || channels == null) return@load
        val q = query.lowercase().trim()
        val words = q.split(Regex("\\s+")).filter { it.length > 1 }
        // Every word, in any order ("doctor who", "who doctor"); exact phrase first.
        val hits = channels.filter { !Kids.isOn(this) || Kids.isKidsCategory(it.name) }.flatMap { ch -> ch.upcoming().filter { p -> val t = p.title.lowercase(); t.contains(q) || words.isNotEmpty() && words.all { it in t } }.map { ch to it } }
            .sortedBy { (_, p) -> if (p.title.lowercase().startsWith(q)) 0 else if (p.title.lowercase().contains(q)) 1 else 2 }.take(20)
        if (hits.isEmpty()) return@load
        val r = row("ontv", "On TV")
        r.list.adapter = CardAdapter(hits, { p -> filmTile(p, always = true) }) { h, (ch, prog) -> bindProgramme(h, ch, prog) }
        rows.addView(r.view)
    }
    // Nothing anywhere: say so, rather than an empty page.
    val host = rows
    fun nothing() {
        if (containerToken[host] != token || isDestroyed || host.childCount > 0) return
        host.addView(GlassUi.text(this, "No results for “$query”", 17f, R.font.inter_semibold, 0x99FFFFFF.toInt()), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(this@search, SIDE); topMargin = dp(this@search, 14f) })
        if (focusResults) searchKeys?.focusKeys()
    }
    handler.postDelayed({ nothing() }, 3_000); handler.postDelayed({ nothing() }, 9_000)
    if (focusResults) {
        rows.post { if (popMenu == null) firstItem()?.requestFocus() }
        handler.postDelayed({ if (tab == "search" && popMenu == null && detail == null && rows.findFocus() == null) firstItem()?.requestFocus() }, 1500)
    }
}
