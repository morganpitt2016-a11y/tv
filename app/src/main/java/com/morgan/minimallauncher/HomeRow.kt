package com.morgan.minimallauncher

/**
 * The sizes of the home screen's rows, in dp, and which apps go where. Laid out like Apple's but a quarter smaller: at
 * Apple's own size the bar looked massive on the wall. Eight apps across below, so the bar's six sit right above theirs.
 */
object HomeRow {
    const val TILE_W = 92
    const val TILE_H = 55
    const val GAP = 19f
    const val COLS = 8
    /** Continue Watching cards: five across, the same width as the apps above them. */
    const val CARD_W = 158
    const val CARD_H = 89
    const val CARD_GAP = 19.7f

    /** The bar holds six: Watch, your first four apps and Settings. The rest of yours lead the row below. */
    const val IN_BAR = 4
    private val FILL = listOf("com.amazon.amazonvideo.livingroom", "com.disney.disneyplus", "bbc.iplayer.android", "com.netflix.ninja",
        "com.google.android.youtube.tv", "com.spotify.tv.android")
    /** The most apps someone can keep as their own. */
    const val MOST = 9

    /**
     * [mine]: the person's own apps in their order (empty = they haven't chosen: the first few apps there are).
     * An empty place in the bar goes to the first of [FILL] that's here, so the bar is always full.
     * [all]: every app on the TV. Gives the apps in the bar, then everything below it (theirs first).
     */
    fun split(mine: List<String>, all: List<String>, hidden: Set<String> = emptySet()): Pair<List<String>, List<String>> {
        val here = all.toSet()
        val own = mine.filter { it in here }.distinct().ifEmpty { all.filter { it !in hidden }.take(IN_BAR) }.take(MOST)
        val spare = (FILL + all).filter { it in here && it !in own && it !in hidden }.distinct()
        val bar = own.take(IN_BAR).let { it + spare.take(IN_BAR - it.size) }
        return bar to (own.drop(IN_BAR) + all.filter { it !in own && it !in bar && it !in hidden })
    }
}
