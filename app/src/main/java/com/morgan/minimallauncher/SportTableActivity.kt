package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.morgan.minimallauncher.GlassUi.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A competition's own page, in dark glass: the table (one per group), and the fixtures and results round by round.
 * Formula 1 has its drivers, teams, races and the live order instead. The only colour is the crests and the teams' own bars.
 */
class SportTableActivity : Activity() {
    companion object {
        const val EXTRA_PATH = "path"; const val EXTRA_NAME = "name"
        internal val BACK = intArrayOf(0xFF1F2026.toInt(), 0xFF101114.toInt(), 0xFF050506.toInt())
        private const val BAR = 0x14FFFFFF
        fun open(c: Context, path: String, name: String) = c.startActivity(Intent(c, SportTableActivity::class.java).putExtra(EXTRA_PATH, path).putExtra(EXTRA_NAME, name))
    }

    private val f1 get() = path.startsWith("racing/f1")
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private val tabs = LinkedHashMap<String, TextView>()
    private var groups: List<SportTables.Group>? = null
    private var fixtures: List<SportTables.Fixture>? = null
    private var tab = "table"
    /** The answers are in (until then a tab says it's loading, not that it failed); you've chosen a tab yourself. */
    private var loaded = false
    private var picked = false
    private var path = ""
    private var compName = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Activation.guard(this)) return
        path = intent.getStringExtra(EXTRA_PATH).orEmpty()
        compName = intent.getStringExtra(EXTRA_NAME).orEmpty().substringBefore(" (").substringBefore(" -")
        val c = this
        val root = FrameLayout(c).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, BACK)
        }
        val top = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(GlassUi.text(c, if (f1) "Formula 1" else compName, 26f, R.font.inter_semibold).apply { letterSpacing = -0.02f }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(c, 26f) })
        val tabList = if (f1) listOf("drivers" to "Drivers", "teams" to "Teams", "races" to "Races", "live" to "Live")
                      else listOf("table" to "Table", "fixtures" to "Fixtures", "results" to "Results")
        for ((id, label) in tabList) {
            val t = pill(label) { picked = true; show(id) }
            tabs[id] = t
            top.addView(t, LinearLayout.LayoutParams(-2, dp(c, 34f)).apply { marginEnd = dp(c, 10f) })
        }
        root.addView(top, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(dp(c, 48f), dp(c, 26f), 0, 0) })

        content = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(c, 48f), dp(c, 8f), dp(c, 48f), dp(c, 60f)) }
        scroll = ScrollView(c).apply { isVerticalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; addView(content) }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { topMargin = dp(c, 80f) })
        setContentView(root)
        UiSounds.attach(this)
        message("Loading…")
        tabs.values.firstOrNull()?.requestFocus()
        if (f1) { loadF1(); return }

        Bg.run {
            val g = try { SportTables.standings(path) } catch (e: Exception) { null }
            val f = try { SportTables.season(path) } catch (e: Exception) { null }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                loaded = true; groups = g; fixtures = f
                // Opens on the table if there is one, otherwise on the fixtures.
                show(if (picked) tab else if (g.isNullOrEmpty()) "fixtures" else "table")
            }
        }
    }

    // ---------- Pieces ----------

    private fun pill(label: String, click: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13.5f; typeface = GlassUi.font(context, R.font.inter_semibold)
        gravity = Gravity.CENTER; setPadding(dp(context, 18f), 0, dp(context, 18f), 0)
        isFocusable = true; isClickable = true
        setOnClickListener { click() }
        setOnFocusChangeListener { v, has -> Motion.spring(v, if (has) 1.06f else 1f); styleTab(this, has) }
        styleTab(this, false)
    }

    private fun styleTab(t: TextView, focused: Boolean) {
        val selected = tabs.entries.firstOrNull { it.value === t }?.key == tab
        t.background = GradientDrawable().apply {
            cornerRadius = dp(this@SportTableActivity, 17f).toFloat()
            setColor(if (focused) 0xFFFFFFFF.toInt() else if (selected) 0x33FFFFFF else 0)
        }
        t.setTextColor(if (focused) 0xFF111114.toInt() else if (selected) 0xFFFFFFFF.toInt() else 0xCCFFFFFF.toInt())
    }

    private fun message(text: String) {
        content.removeAllViews()
        content.addView(TextView(this).apply { this.text = text; setTextColor(0x99FFFFFF.toInt()); textSize = 14f }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(this@SportTableActivity, 30f) })
    }

    private fun show(id: String) {
        tab = id
        building++          // whatever was still being added belongs to the page before
        handler.removeCallbacks(liveAgain)
        tabs.forEach { (_, t) -> styleTab(t, t.isFocused) }
        if (!loaded && id != "live") { message("Loading…"); return }
        when (id) {
            "drivers" -> showF1Table(drivers = true)
            "teams" -> showF1Table(drivers = false)
            "races" -> showF1Races()
            "live" -> showF1Live()
            "table" -> showTable()
            "fixtures" -> showRounds(results = false)
            "results" -> showRounds(results = true)
        }
        scroll.scrollTo(0, 0)
    }

    // ---------- Formula 1 ----------

    private var f1Drivers: List<F1.Row>? = null
    private var f1Teams: List<F1.Row>? = null
    private var f1Races: List<F1.Race>? = null
    /** The season being shown: over the winter that's still last year's. */
    private val year get() = java.util.Calendar.getInstance().apply { f1Races?.maxOfOrNull { it.start }?.takeIf { it > 0 }?.let { timeInMillis = it } }.get(java.util.Calendar.YEAR)

    private fun loadF1() {
        Bg.run {
            val st = try { F1.standings() } catch (e: Exception) { null }
            val races = try { F1.races() } catch (e: Exception) { null }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                loaded = true
                f1Drivers = st?.first; f1Teams = st?.second; f1Races = races
                val on = if (picked) tab else "drivers"
                if (on != "live") show(on)
            }
        }
    }

    private fun f1Heading(text: String) = GlassUi.text(this, text, 17f, R.font.inter_semibold)
    private fun headingAt() = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(this@SportTableActivity, 4f); topMargin = dp(this@SportTableActivity, 14f); bottomMargin = dp(this@SportTableActivity, 9f) }

    private fun glassSheet() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false
        background = GradientDrawable().apply { cornerRadius = dp(context, 22f).toFloat(); setColor(BAR); setStroke(dp(context, 1f), 0x14FFFFFF) }
        setPadding(dp(context, 8f), dp(context, 8f), dp(context, 8f), dp(context, 8f))
    }
    private fun hairline(to: LinearLayout) = to.addView(View(this).apply { setBackgroundColor(0x12FFFFFF) }, LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(this@SportTableActivity, 44f); marginEnd = dp(this@SportTableActivity, 14f) })
    private fun num(t: String, colours: android.content.res.ColorStateList, bold: Boolean = false, size: Float = 14.5f) =
        GlassUi.rowText(this, t, size, if (bold) R.font.inter_semibold else R.font.inter_medium, colours).apply { gravity = Gravity.CENTER; maxLines = 1; fontFeatureSettings = "tnum" }
    /** The team's own colour as a thin bar, as Apple does it: never a block behind the words. */
    private fun teamBar(team: F1.Team?) = View(this).apply { background = GradientDrawable().apply { cornerRadius = dp(context, 2f).toFloat(); setColor(team?.colour ?: 0xFF6A6A74.toInt()) } }

    /** Position, the team's colour, the name and the points, on one sheet of glass. */
    private fun showF1Table(drivers: Boolean) {
        val list = if (drivers) f1Drivers else f1Teams
        if (list.isNullOrEmpty()) { message(if (list == null) "Couldn’t load the standings. Check the internet connection." else "No standings yet."); return }
        content.removeAllViews()
        val c = this
        content.addView(f1Heading("$year ${if (drivers) "Drivers" else "Teams"}"), headingAt())
        // Two columns: the top half on the left, the rest on the right.
        val half = (list.size + 1) / 2
        val cols = LinearLayout(c).apply { clipChildren = false; gravity = Gravity.TOP }
        for ((i, part) in listOf(list.take(half), list.drop(half)).withIndex()) {
            val sheet = glassSheet()
            part.forEachIndexed { n, row -> if (n > 0) hairline(sheet); sheet.addView(f1Row(row, drivers), LinearLayout.LayoutParams(-1, dp(c, 41f))) }
            cols.addView(sheet, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i == 1) marginStart = dp(c, 20f) })
        }
        content.addView(cols, LinearLayout.LayoutParams(-1, -2))
    }

    private fun f1Row(r: F1.Row, driver: Boolean): View {
        val c = this
        val row = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; isFocusable = true; setPadding(dp(c, 14f), 0, 0, 0)
            background = glassRow(13f)
            contentDescription = "${r.rank}, ${r.name}, ${r.pts} points"
        }
        GlassUi.focusLift(row, 1.03f)
        row.addView(num(r.rank.toString(), soft).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(dp(c, 30f), -2))
        row.addView(teamBar(r.team), LinearLayout.LayoutParams(dp(c, 4f), dp(c, 20f)))
        row.addView(GlassUi.rowText(c, r.name, 15.5f, R.font.inter_semibold, white).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(c, 13f) })
        if (driver && r.team != null) row.addView(GlassUi.rowText(c, r.team.name, 12f, R.font.inter_medium, soft).apply { maxLines = 1 },
            LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 8f) })
        row.addView(num(r.pts, white, bold = true, size = 16f), LinearLayout.LayoutParams(dp(c, 62f), -2))
        return row
    }

    private val raceDay = SimpleDateFormat("d MMM", Locale.UK)

    private fun showF1Races() {
        val races = f1Races
        if (races.isNullOrEmpty()) { message("Couldn’t load the race calendar. Check the internet connection."); return }
        content.removeAllViews()
        val c = this
        val now = System.currentTimeMillis()
        val nextIdx = races.indexOfFirst { it.end > now }
        content.addView(f1Heading("$year Races"), headingAt())
        var focusMe: View? = null
        for (pair in races.withIndex().chunked(2)) {
            val row = LinearLayout(c).apply { clipChildren = false }
            pair.forEachIndexed { k, (i, r) ->
                val done = r.end < now
                val next = i == nextIdx
                val card = LinearLayout(c).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(dp(c, 18f), 0, dp(c, 18f), 0)
                    background = glassRow(18f, if (next) 0x2EFFFFFF else BAR); alpha = if (done) 0.55f else 1f
                    isFocusable = true; isClickable = true
                    contentDescription = r.name
                    setOnClickListener { if (done) GlassUi.toast(this@SportTableActivity, "This race is over. Its points are in the standings") else remindRace(r) }
                }
                GlassUi.focusLift(card, 1.03f)
                if (next) focusMe = card
                card.addView(num("${i + 1}", soft).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(dp(c, 32f), -2))
                card.addView(GlassUi.rowText(c, r.name, 14.5f, R.font.inter_semibold, white).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
                card.addView(GlassUi.rowText(c, (if (next) "Next  ·  " else "") + raceDay.format(Date(r.start)) + " – " + raceDay.format(Date(r.end)), 12f, R.font.inter_medium, if (next) white else soft),
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 8f) })
                row.addView(card, LinearLayout.LayoutParams(0, dp(c, 46f), 1f).apply { if (k == 1) marginStart = dp(c, 16f) })
            }
            if (pair.size == 1) row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(c, 16f) })
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(c, 8f) })
        }
        focusMe?.let { v -> v.post { scroll.smoothScrollTo(0, ((v.parent as View).top - dp(c, 120f)).coerceAtLeast(0)) } }
    }

    /** OK on a race: a reminder before the race on whichever channel the guide has it on. */
    private fun remindRace(r: F1.Race) {
        val app = applicationContext
        LiveGuide.load(this) { guide ->
            Bg.run {
                val raceStart = r.end - 2 * 3_600_000L
                val follow = Sport.Follow(path, null, "Formula 1", "F1", "", null, "")
                val m = Sport.Match("f1_${r.start}", raceStart, r.name, "", "", "", "", "", "", "pre", "", "Formula 1", null, null, false, follow)
                val ch = Sport.channelFor(m, guide.orEmpty())
                val live = ch?.let { Sport.liveFor(app, it) }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    if (live == null) GlassUi.toast(this, "Not on your channels yet. It shows nearer race weekend")
                    else {
                        Reminders.add(this, Reminders.Item(live.id, live.name, live.category, r.name, raceStart - 10 * 60_000L))
                        GlassUi.toast(this, "We’ll remind you before the race (on ${live.name})")
                    }
                }
            }
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val liveAgain = Runnable { if (tab == "live") showF1Live(first = false) }
    private var onScreen = false

    override fun onStart() { super.onStart(); onScreen = true; if (tab == "live" && f1) { handler.removeCallbacks(liveAgain); liveAgain.run() } }
    override fun onStop() { super.onStop(); onScreen = false; handler.removeCallbacks(liveAgain) }

    /** The order while a session's running: position, team colour, driver, gap. Kept up to date while you're on it. */
    private fun showF1Live(first: Boolean = true) {
        if (first) message("Checking for a session on track…")
        Bg.run {
            var answered = true
            val live = try { F1.live() } catch (e: Exception) { answered = false; null }
            runOnUiThread {
                if (isDestroyed || tab != "live") return@runOnUiThread
                handler.removeCallbacks(liveAgain)
                if (onScreen) handler.postDelayed(liveAgain, 20_000)
                if (!answered) { if (first) message("Couldn’t check just now. Trying again shortly."); return@runOnUiThread }
                if (live == null) {
                    val next = f1Races?.firstOrNull { it.end > System.currentTimeMillis() }
                    message("Nothing on track right now." + (next?.let { "\nNext: ${it.name}, ${raceDay.format(Date(it.start))} – ${raceDay.format(Date(it.end))}" } ?: ""))
                    return@runOnUiThread
                }
                val c = this
                val was = content.findFocus()?.tag; val at = scroll.scrollY
                content.removeAllViews()
                content.addView(f1Heading(live.first), headingAt())
                val sheet = glassSheet()
                live.second.forEachIndexed { i, r ->
                    if (i > 0) hairline(sheet)
                    val row = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; isFocusable = true; tag = r.code; setPadding(dp(c, 14f), 0, dp(c, 14f), 0); background = glassRow(13f) }
                    GlassUi.focusLift(row, 1.02f)
                    row.addView(num(r.pos.toString(), soft).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(dp(c, 30f), -2))
                    row.addView(teamBar(r.team), LinearLayout.LayoutParams(dp(c, 4f), dp(c, 18f)))
                    row.addView(GlassUi.rowText(c, r.name.ifBlank { r.code }, 15f, R.font.inter_semibold, white).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(c, 13f) })
                    row.addView(num(if (r.pos == 1) "Leader" else r.gap, soft, size = 13.5f), LinearLayout.LayoutParams(-2, -2))
                    sheet.addView(row, LinearLayout.LayoutParams(-1, dp(c, 34f)))
                }
                content.addView(sheet, LinearLayout.LayoutParams(dp(c, 460f), -2))
                if (was != null) { content.findViewWithTag<View>(was)?.requestFocus(); scroll.scrollTo(0, at) }
            }
        }
    }

    // ---------- Table ----------

    private fun showTable() {
        val g = groups
        if (g.isNullOrEmpty()) { message(if (g == null) "Couldn’t load the table. Check the internet connection." else "No table for this competition yet."); return }
        content.removeAllViews()
        val c = this
        // Two groups side by side (like Northern and Southern Hemisphere); more stack in pairs.
        for (pair in g.chunked(2)) {
            val row = LinearLayout(c).apply { gravity = Gravity.TOP; clipChildren = false }
            pair.forEachIndexed { i, grp ->
                row.addView(glassTable(grp), LinearLayout.LayoutParams(0, -2, 1f).apply { if (i == 1) marginStart = dp(c, 28f) })
            }
            if (pair.size == 1 && g.size > 1) row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(c, 28f) })
            content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 14f) })
        }
    }

    private val white = android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt())
    private val soft = android.content.res.ColorStateList.valueOf(0x99FFFFFF.toInt())
    /** Lighter glass when you're on it, not solid white: Liverpool's and Tottenham's crests are white themselves. */
    private fun glassRow(radius: Float, idle: Int = 0) = android.graphics.drawable.StateListDrawable().apply {
        val r = dp(this@SportTableActivity, radius).toFloat()
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { cornerRadius = r; setColor(0x3DFFFFFF); setStroke(dp(this@SportTableActivity, 1f), 0x8CFFFFFF.toInt()) })
        addState(intArrayOf(), GradientDrawable().apply { cornerRadius = r; setColor(idle) })
    }

    /** One sheet of dark glass with a hairline between teams; the row you're on lights up. */
    private fun glassTable(g: SportTables.Group): View {
        val c = this
        val alone = groups?.size == 1
        val football = path.startsWith("soccer/")
        val w = dp(c, if (alone) 58f else 34f); val last = dp(c, if (alone) 70f else 46f)
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; clipChildren = false }
        if (!alone) col.addView(GlassUi.text(c, g.name.ifBlank { "Table" }, 17f, R.font.inter_semibold), LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 4f); bottomMargin = dp(c, 9f) })
        val sheet = glassSheet()
        val head = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(c, 14f), 0, 0, 0) }
        head.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
        for (h in if (football) listOf("P", "W", "D", "L", "GD") else listOf("P", "W", "D", "L", "PD", "BP")) head.addView(num(h, soft, size = 12f), LinearLayout.LayoutParams(w, -2))
        head.addView(num("Pts", soft, size = 12f), LinearLayout.LayoutParams(last, -2))
        sheet.addView(head, LinearLayout.LayoutParams(-1, dp(c, 26f)))
        g.rows.forEachIndexed { i, r ->
            if (i > 0) hairline(sheet)
            val row = LinearLayout(c).apply {
                gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true; setPadding(dp(c, 14f), 0, 0, 0)
                background = glassRow(13f)
                contentDescription = "${r.rank}, ${r.name}, ${r.pts} points"
                setOnClickListener { TeamActivity.open(c, path, r.name, r.abbr, r.logo, r.id) }
            }
            GlassUi.focusLift(row, if (alone) 1.015f else 1.03f)
            row.addView(num(r.rank.toString(), soft).apply { gravity = Gravity.START }, LinearLayout.LayoutParams(dp(c, 30f), -2))
            row.addView(ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER; r.logo?.let { ImageLoader.crest(this, it) } }, LinearLayout.LayoutParams(dp(c, 25f), dp(c, 25f)))
            row.addView(GlassUi.rowText(c, if (alone) r.name.ifBlank { r.abbr } else r.name.takeIf { it.length <= 16 } ?: r.abbr.ifBlank { r.name }, 15.5f, R.font.inter_semibold, white).apply {
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(c, 13f) })
            for (v in listOfNotNull(r.p, r.w, r.d, r.l, r.pd, r.bp.takeIf { !football })) row.addView(num(v, soft), LinearLayout.LayoutParams(w, -2))
            row.addView(num(r.pts, white, bold = true, size = 16f), LinearLayout.LayoutParams(last, -2))
            sheet.addView(row, LinearLayout.LayoutParams(-1, dp(c, 41f)))
        }
        col.addView(sheet, LinearLayout.LayoutParams(-1, -2))
        return col
    }

    // ---------- Fixtures / results by round ----------

    private val dayFmt = SimpleDateFormat("EEE d MMM", Locale.UK)
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.UK)

    private fun showRounds(results: Boolean) {
        val all = fixtures
        if (all == null) { message("Couldn’t load the fixtures. Check the internet connection."); return }
        val list = if (results) all.filter { it.finished } else all.filter { !it.finished }
        if (list.isEmpty()) { message(if (results) "No results yet." else "No more fixtures this season."); return }
        content.removeAllViews()
        val c = this
        val rounds = list.groupBy { it.round }.toList().let { if (results) it.reversed() else it }
        // A season is hundreds of matches: the first screenful now, the rest a few rows at a time so nothing stutters.
        val steps = ArrayList<() -> Unit>()
        for ((round, ms) in rounds) {
            steps += { content.addView(GlassUi.text(c, round.ifBlank { if (results) "Results" else "Fixtures" }, 17f, R.font.inter_semibold), headingAt()) }
            for (pair in ms.sortedBy { it.start }.chunked(2)) steps += {
                val row = LinearLayout(c).apply { clipChildren = false }
                pair.forEachIndexed { i, m -> row.addView(glassCard(m), LinearLayout.LayoutParams(0, dp(c, 92f), 1f).apply { if (i == 1) marginStart = dp(c, 20f) }) }
                if (pair.size == 1) row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(c, 20f) })
                content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(c, 12f) })
            }
        }
        val mine = building
        fun more(from: Int) {
            if (mine != building || isDestroyed) return
            val to = minOf(steps.size, from + if (from == 0) 7 else 2)
            for (i in from until to) steps[i]()
            if (to < steps.size) content.postOnAnimation { more(to) }
        }
        more(0)
    }

    private var building = 0

    /** Spoilers are off, or this is one you've recorded and not watched yet. */
    private fun hidden(m: SportTables.Fixture) = Sport.spoilersHidden(this) || Shield.hidesMatch(this, m.home, m.away)

    /** Both teams by name with their scores, then when and where. */
    private fun glassCard(m: SportTables.Fixture): View {
        val c = this
        val card = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isClickable = true
            background = glassRow(18f, BAR)
            setPadding(dp(c, 18f), 0, dp(c, 16f), 0)
            contentDescription = "${m.home} v ${m.away}"
            setOnClickListener { openMatch(m) }
        }
        GlassUi.focusLift(card, 1.03f)
        val scores = (m.finished || m.live) && !hidden(m)
        val h = m.homeScore.toIntOrNull() ?: 0; val a = m.awayScore.toIntOrNull() ?: 0
        fun side(logo: String?, name: String, score: String, lost: Boolean) = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; isDuplicateParentStateEnabled = true
            addView(ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER; logo?.let { ImageLoader.crest(this, it) } }, LinearLayout.LayoutParams(dp(c, 24f), dp(c, 24f)))
            val ink = if (lost) soft else white
            addView(GlassUi.rowText(c, name, 14.5f, R.font.inter_semibold, ink).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(c, 11f) })
            if (scores) addView(GlassUi.rowText(c, score, 17f, R.font.inter_semibold, ink).apply { fontFeatureSettings = "tnum" }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(c, 8f) })
        }
        val teams = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
        teams.addView(side(m.homeLogo, m.home, m.homeScore, scores && m.finished && h < a))
        teams.addView(side(m.awayLogo, m.away, m.awayScore, scores && m.finished && a < h), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 9f) })
        card.addView(teams, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(View(c).apply { setBackgroundColor(0x1FFFFFFF) }, LinearLayout.LayoutParams(1, dp(c, 52f)).apply { marginStart = dp(c, 16f); marginEnd = dp(c, 16f) })
        val d = Date(m.start)
        val whenWhere = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; isDuplicateParentStateEnabled = true }
        whenWhere.addView(GlassUi.rowText(c, if (m.live) "Live · ${m.detail}" else if (m.finished) "Full time" else timeFmt.format(d), 13.5f, R.font.inter_semibold, white).apply { maxLines = 1 })
        whenWhere.addView(GlassUi.rowText(c, dayFmt.format(d), 12f, R.font.inter_medium, soft).apply { maxLines = 1 }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 2f) })
        if (m.venue.isNotBlank()) whenWhere.addView(GlassUi.rowText(c, m.venue.substringBefore(","), 12f, R.font.inter_medium, soft).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 2f) })
        card.addView(whenWhere, LinearLayout.LayoutParams(dp(c, 124f), -2))
        return card
    }

    /** On now: watch it. Coming up: a reminder on the channel it's on. */
    private fun openMatch(m: SportTables.Fixture) {
        if (m.finished) {
            // A result: pick a side to see that team, or look for the replay.
            GlassDialog(this).title(if (hidden(m)) "${m.home} v ${m.away}" else "${m.home} ${m.homeScore}–${m.awayScore} ${m.away}")
                .button("Find Replays & Highlights", GlassDialog.Style.BOLD) {
                    startActivity(Intent(this, WatchActivity::class.java).putExtra(WatchActivity.EXTRA_TAB, "search").putExtra(WatchActivity.EXTRA_QUERY, "${m.home} v ${m.away}"))
                }
                .button(m.home) { TeamActivity.open(this, path, m.home, m.homeAbbr, m.homeLogo, m.homeId) }
                .button(m.away) { TeamActivity.open(this, path, m.away, m.awayAbbr, m.awayLogo, m.awayId) }
                .button("Cancel").show()
            return
        }
        val app = applicationContext
        val now = m.live || m.start - System.currentTimeMillis() < 20 * 60_000L
        if (now) { if (MatchFinder.busy) return; MatchFinder.busy = true; GlassUi.toast(this, "Finding the match on Dodgy Box…") }
        LiveGuide.load(this) { guide ->
            Bg.run {
                val follow = Sport.Follow(path, null, compName, compName, "", null, "")
                val asMatch = Sport.Match(m.id, m.start, "${m.home} v ${m.away}", m.home, m.away, m.homeAbbr, m.awayAbbr, m.homeScore, m.awayScore,
                    m.state, m.detail, compName, m.homeLogo, m.awayLogo, true, follow)
                val ch = Sport.channelFor(asMatch, guide.orEmpty())
                val live = try { if (now) MatchFinder.channel(app, asMatch, ch) else ch?.let { Sport.liveFor(app, it) } } finally { if (now) MatchFinder.busy = false }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    when {
                        live == null -> GlassUi.toast(this, "Not on your channels yet. It may show closer to the day")
                        m.live || m.start - System.currentTimeMillis() < 20 * 60_000L ->
                            PlayerActivity.play(this, Xtream.liveUrl(app, live.id), live.name, live = true, subtitle = "${m.home} v ${m.away}", eyebrow = "LIVE",
                                alt = Xtream.liveUrl(app, live.id, hls = true), liveId = live.id, liveCat = live.category)
                        else -> {
                            Reminders.add(this, Reminders.Item(live.id, live.name, live.category, "${m.home} v ${m.away}", m.start - 5 * 60_000L))
                            GlassUi.toast(this, "We’ll remind you 5 minutes before kick-off (on ${live.name})")
                        }
                    }
                }
            }
        }
    }
}
