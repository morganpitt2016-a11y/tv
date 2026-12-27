package com.morgan.minimallauncher

/** Record: straight from Dodgy Box's library when it has it, otherwise as it's broadcast. */
internal fun recordProgramme(a: android.app.Activity, ch: Xtream.Live, g: LiveGuide.Channel?, prog: LiveGuide.Programme?, series: Boolean) {
    val app = a.applicationContext
    val title = prog?.let { LibraryRecordings.cleanTitle(it.title) } ?: ch.name
    GlassUi.toast(a, "Looking for $title on Dodgy Box…")
    Bg.run {
        val show = try { if (prog != null) Xtream.findSeries(app, title, 0) else null } catch (e: Exception) { null }
        val eps = try { show?.let { Xtream.episodes(app, it) } } catch (e: Exception) { null }.orEmpty()
        val film = if (show == null && prog != null) try { Xtream.findVod(app, title, 0) } catch (e: Exception) { null } else null
        a.runOnUiThread {
            if (a.isDestroyed) return@runOnUiThread
            val now = System.currentTimeMillis()
            when {
                show != null && series -> {
                    LibraryRecordings.add(app, LibraryRecordings.Item("series", title, 0, 0, show.cover ?: prog?.image, ch.name, now))
                    GlassUi.toast(a, "$title recorded - the whole series (${eps.size} episodes) is in Recordings")
                }
                show != null && prog != null && LibraryRecordings.matchEpisode(prog, eps) != null -> {
                    val e = LibraryRecordings.matchEpisode(prog, eps)!!
                    LibraryRecordings.add(app, LibraryRecordings.Item("episode", title, e.season, e.number, e.image ?: show.cover, ch.name, now))
                    GlassUi.toast(a, "$title S${e.season} E${e.number} recorded - it's in Recordings")
                }
                film != null -> {
                    LibraryRecordings.add(app, LibraryRecordings.Item("film", title, 0, 0, film.icon ?: prog?.image, ch.name, now))
                    GlassUi.toast(a, "$title recorded - it's in Recordings")
                }
                else -> recordBroadcast(a, ch, g, prog, series)       // not in the library: record it off air
            }
        }
    }
}

/** Records the programme as it's broadcast (or links the series in the guide) when Dodgy Box doesn't have it. */
private fun recordBroadcast(a: android.app.Activity, ch: Xtream.Live, g: LiveGuide.Channel?, prog: LiveGuide.Programme?, series: Boolean) {
    when {
        series && g != null && prog != null -> {
            val n = TiviRecorder.addSeries(a, g, prog, LiveGuide.cached() ?: listOf(g))
            GlassUi.toast(a, "Series linked - ${if (n > 0) "$n episode${if (n == 1) "" else "s"} will record" else "new episodes will record"}")
        }
        prog == null || prog.isOn() -> {
            Recordings.start(a.applicationContext, g?.name ?: ch.name, prog?.title ?: ch.name, prog?.stop ?: (System.currentTimeMillis() + 3_600_000L), prog?.image)
            GlassUi.toast(a, "Recording ${prog?.title ?: ch.name}")
        }
        g != null && prog != null -> { TiviRecorder.schedule(a, g, prog); GlassUi.toast(a, "Will record ${prog.title}") }
        else -> GlassUi.toast(a, "Can't record this channel")
    }
}
