package com.morgan.minimallauncher

/** Record: straight from Dodgy Box's library when it has it, otherwise as it's broadcast. */
internal fun recordProgramme(a: android.app.Activity, ch: Xtream.Live, g: LiveGuide.Channel?, prog: LiveGuide.Programme?, series: Boolean) {
    val app = a.applicationContext
    val title = prog?.let { LibraryRecordings.cleanTitle(it.title) } ?: ch.name
    GlassUi.toast(a, "Looking for $title on Dodgy Box…")
    Bg.run {
        val show = try { if (prog != null) Xtream.findSeries(app, title, 0) else null } catch (e: Exception) { null }
        val eps = try { show?.let { Xtream.episodes(app, it) } } catch (e: Exception) { null }.orEmpty()
        // The library is only searched by name, so make sure it's the same thing: a film needs to be film-length, and of the
        // year the guide gives; a series needs the listing's own episode in it. Otherwise it's recorded off air.
        val film = if (show == null && prog != null && filmLength(prog)) try { Xtream.findVod(app, title, yearIn(prog)) } catch (e: Exception) { null } else null
        val episode = prog?.let { LibraryRecordings.matchEpisode(it, eps) }
        a.runOnUiThread {
            if (a.isDestroyed) return@runOnUiThread
            val now = System.currentTimeMillis()
            when {
                show != null && series && (episode != null || prog?.desc.isNullOrBlank()) -> {
                    LibraryRecordings.add(app, LibraryRecordings.Item("series", title, 0, 0, show.cover ?: prog?.image, ch.name, now))
                    GlassUi.toast(a, "$title recorded - the whole series (${eps.size} episodes) is in Recordings")
                }
                show != null && episode != null -> {
                    val e = episode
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

/** Long enough to be a film, with adverts, and not a whole day of sport. */
internal fun filmLength(p: LiveGuide.Programme) = p.stop - p.start in 70 * 60_000L..5 * 3600_000L

/** The year a listing gives in brackets, "(2015)", or 0. */
internal fun yearIn(p: LiveGuide.Programme): Int =
    Regex("[(\\[]((?:19|20)\\d{2})[)\\]]").find(p.title + " " + p.episode + " " + p.desc)?.groupValues?.get(1)?.toIntOrNull() ?: 0

/** Records the programme as it's broadcast (or links the series in the guide) when Dodgy Box doesn't have it. */
private fun recordBroadcast(a: android.app.Activity, ch: Xtream.Live, g: LiveGuide.Channel?, prog: LiveGuide.Programme?, series: Boolean) {
    when {
        series && g != null && prog != null -> {
            val n = TiviRecorder.addSeries(a, g, prog, LiveGuide.cached() ?: listOf(g))
            // The one that's on now counts too (only later ones used to be recorded).
            if (prog.isOn() && Recordings.list(a).none { Recordings.isCapturing(it) && it.title == prog.title })
                Recordings.start(a.applicationContext, g.name, prog.title, prog.stop, prog.image)
            GlassUi.toast(a, "Series linked - ${if (prog.isOn()) "recording this one now, and " else ""}${if (n > 0) "$n episode${if (n == 1) "" else "s"} will record" else "new episodes will record"}")
        }
        prog == null || prog.isOn() -> {
            Recordings.start(a.applicationContext, g?.name ?: ch.name, prog?.title ?: ch.name, prog?.stop ?: (System.currentTimeMillis() + 3_600_000L), prog?.image)
            GlassUi.toast(a, "Recording ${prog?.title ?: ch.name}")
        }
        g != null && prog != null -> { 
            val other = TiviRecorder.clash(a, g, prog)
            TiviRecorder.schedule(a, g, prog)
            GlassUi.toast(a, "Will record ${prog.title}" + (other?.let { ". It overlaps $it, and Dodgy Box may only allow one at a time" } ?: ""))
        }
        else -> GlassUi.toast(a, "Can't record this channel")
    }
}
