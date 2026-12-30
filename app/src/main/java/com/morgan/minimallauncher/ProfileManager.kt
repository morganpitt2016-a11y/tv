package com.morgan.minimallauncher

import android.content.Context

/**
 * Local, on-device profiles (like the Person 1 / Person 2 switcher on
 * Apple TV). Each profile has its own dock apps and order, favourites,
 * wallpaper, watch history and recommendations - no accounts, no
 * sign-in, all stored on the TV.
 */
object ProfileManager {
    private const val KEY_PROFILES = "profiles"
    private const val KEY_ACTIVE = "active_profile"
    private const val KEY_PINNED_PREFIX = "pinned_"
    private val DEFAULT_PROFILES = listOf("Person 1", "Person 2")

    fun getProfiles(context: Context): List<String> {
        val prefs = context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PROFILES, null) ?: return DEFAULT_PROFILES
        val list = raw.split(",").filter { it.isNotBlank() }
        return list.ifEmpty { DEFAULT_PROFILES }
    }

    fun addProfile(context: Context, typed: String) {
        val name = typed.replace(",", " ").trim()          // commas separate the names where they're kept
        if (name.isEmpty()) return
        val profiles = getProfiles(context).toMutableList()
        if (!profiles.contains(name)) {
            profiles.add(name)
            context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE).edit()
                .putString(KEY_PROFILES, profiles.joinToString(","))
                .apply()
        }
    }

    fun removeProfile(context: Context, name: String) {
        val profiles = getProfiles(context).toMutableList()
        profiles.remove(name)
        if (profiles.isEmpty()) profiles.add(DEFAULT_PROFILES.first())
        val prefs = context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PROFILES, profiles.joinToString(","))
            .remove(KEY_PINNED_PREFIX + name).remove("fav_$name").remove("wall_$name")
            .apply()
        // Nothing of theirs is left for the next person with the same name; their recordings pass to whoever is first.
        moveKept(context, Accounts.scoped(context, name), null, recordingsTo = Accounts.scoped(context, profiles[0]))
        ProfileStyle.forget(context, name)
        Prefs.setString(context, "sync_base_$name", null)
        if (getActiveProfile(context) == name) setActiveProfile(context, profiles[0])
    }

    fun getActiveProfile(context: Context): String {
        val prefs = context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE)
        val active = prefs.getString(KEY_ACTIVE, null)
        val profiles = getProfiles(context)
        return if (active != null && profiles.contains(active)) active else profiles.first()
    }

    /** The active person, as a key that's unique across accounts (for history, My List…). */
    fun activeKey(context: Context) = Accounts.scoped(context, getActiveProfile(context))

    /** A storage key that belongs to the person watching right now. */
    fun scope(context: Context, key: String) = "$key@${activeKey(context)}"

    fun renameProfile(context: Context, old: String, new: String) {
        val name = new.trim().replace(",", "")
        if (name.isEmpty() || name == old || getProfiles(context).contains(name)) return
        val prefs = context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE)
        val e = prefs.edit().putString(KEY_PROFILES, getProfiles(context).map { if (it == old) name else it }.joinToString(","))
        for (prefix in listOf(KEY_PINNED_PREFIX, "fav_", "wall_")) prefs.getString(prefix + old, null)?.let { e.putString(prefix + name, it).remove(prefix + old) }
        if (prefs.getString(KEY_ACTIVE, null) == old) e.putString(KEY_ACTIVE, name)
        e.apply()
        ProfileStyle.rename(context, old, name)
        Prefs.setString(context, "sync_base_$old", null)          // a new name is a new place online: join it afresh
        // Everything else they have is stored by name too (places in films, the Kids lock, subtitle style…): all of it moves.
        val to = Accounts.scoped(context, name)
        moveKept(context, Accounts.scoped(context, old), to, recordingsTo = to)
    }

    /** Everything kept for the person [from] ("…@Sam" and a few older lists) moves to [to], or is deleted if that's null. */
    internal fun moveKept(context: Context, from: String, to: String?, recordingsTo: String) {
        val p = context.getSharedPreferences("launcher_settings", Context.MODE_PRIVATE)
        val e = p.edit()
        for ((k, v) in p.all) {
            val name = when {
                k.endsWith("@$from") || k == "watch_history_$from" || k == "watch_list_$from" -> k.removeSuffix(from) + to
                k.startsWith("last_title_${from}_") -> "last_title_${to}_" + k.removePrefix("last_title_${from}_")
                else -> continue
            }
            e.remove(k)
            if (to != null) when (v) {
                is Boolean -> e.putBoolean(name, v); is Int -> e.putInt(name, v); is Long -> e.putLong(name, v)
                is Float -> e.putFloat(name, v); is String -> e.putString(name, v)
            }
        }
        for (k in listOf("recordings", "rec_schedule", "rec_series")) try {
            val a = org.json.JSONArray(p.getString(k, null) ?: continue)
            for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.optString("o") == from) it.put("o", recordingsTo) }
            e.putString(k, a.toString())
        } catch (x: Exception) {}
        e.apply()
    }

    fun setActiveProfile(context: Context, name: String) {
        context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE).edit()
            .putString(KEY_ACTIVE, name)
            .apply()
    }

    fun getPinnedApps(context: Context, profile: String = getActiveProfile(context)): Set<String> {
        val prefs = context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PINNED_PREFIX + profile, "") ?: ""
        return raw.split(",").filter { it.isNotBlank() }.toSet()
    }

    fun setPinnedApps(context: Context, profile: String, packages: Set<String>) {
        // Keep the existing order; newly added apps go on the end.
        val order = getDockOrder(context, profile).filter { it in packages } + packages.filter { it !in getDockOrder(context, profile) }
        setDockOrder(context, profile, order)
    }

    /** The dock apps in the order this profile arranged them. */
    fun getDockOrder(context: Context, profile: String = getActiveProfile(context)): List<String> {
        val prefs = context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE)
        return (prefs.getString(KEY_PINNED_PREFIX + profile, "") ?: "").split(",").filter { it.isNotBlank() }.distinct()
    }

    fun setDockOrder(context: Context, profile: String, packages: List<String>) {
        context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE).edit()
            .putString(KEY_PINNED_PREFIX + profile, packages.distinct().joinToString(","))
            .apply()
    }

    /** Moves an app left (-1) or right (+1) in the dock. [shown] is the dock as currently displayed. */
    fun moveInDock(context: Context, pkg: String, delta: Int, shown: List<String>) {
        val profile = getActiveProfile(context)
        val order = getDockOrder(context, profile).ifEmpty { shown }.toMutableList()
        val i = order.indexOf(pkg)
        if (i < 0) return
        val j = (i + delta).coerceIn(0, order.size - 1)
        order.removeAt(i)
        order.add(j, pkg)
        setDockOrder(context, profile, order)
    }

    fun removeFromDock(context: Context, pkg: String, shown: List<String>) {
        val profile = getActiveProfile(context)
        setDockOrder(context, profile, getDockOrder(context, profile).ifEmpty { shown }.filter { it != pkg })
    }

    fun addToDock(context: Context, pkg: String, shown: List<String>) {
        val profile = getActiveProfile(context)
        val order = getDockOrder(context, profile).ifEmpty { shown }
        if (pkg !in order) setDockOrder(context, profile, order + pkg)
    }

    // ---------- Favourites ----------

    fun getFavourites(context: Context, profile: String = getActiveProfile(context)): List<String> =
        (context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE).getString("fav_$profile", "") ?: "")
            .split(",").filter { it.isNotBlank() }

    fun isFavourite(context: Context, pkg: String) = pkg in getFavourites(context)

    fun toggleFavourite(context: Context, pkg: String): Boolean {
        val profile = getActiveProfile(context)
        val favs = getFavourites(context, profile).toMutableList()
        val nowFav = if (favs.remove(pkg)) false else { favs.add(0, pkg); true }
        context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE).edit().putString("fav_$profile", favs.joinToString(",")).apply()
        return nowFav
    }

    // ---------- Wallpaper ----------

    /** "all", "cat:<id>", "photo:<n>" or "album" - see WallpaperLibrary. */
    fun getWallpaper(context: Context, profile: String = getActiveProfile(context)): String =
        context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE).getString("wall_$profile", null)
            ?: if (getProfiles(context).indexOf(profile) == 1) "cat:lakes" else "all"

    fun setWallpaper(context: Context, value: String) {
        context.getSharedPreferences(Accounts.profilesPrefs(context), Context.MODE_PRIVATE).edit().putString("wall_${getActiveProfile(context)}", value).apply()
    }
}
