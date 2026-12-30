package com.morgan.minimallauncher

import android.app.Activity
import android.content.Context

/**
 * Kids profiles: only children's channels, films and series, and leaving the profile needs the PIN
 * (the same PIN as Master / Base).
 */
object Kids {
    private fun key(c: Context, profile: String = ProfileManager.getActiveProfile(c)) = "kids@" + Accounts.scoped(c, profile)

    fun isOn(c: Context) = Prefs.bool(c, key(c), false)

    fun isKidsProfile(c: Context, profile: String) = Prefs.bool(c, key(c, profile), false)

    fun set(c: Context, on: Boolean) = Prefs.setBool(c, key(c), on)

    /** Children's names for categories ("Kids", "Family", "Cartoons", "Disney"...). */
    private val KIDS = Regex("(?i)\\b(kid|kids|child|children|family|cartoon|cartoons|animat|animation|disney|pixar|junior|nick|nickelodeon|cbeebies|cbbc|boomerang|baby|toddler|dreamworks)")

    fun isKidsCategory(name: String) = KIDS.containsMatchIn(name)

    // What a Kids profile may open, however it's asked for (voice and the phone remote as well as the screens). Off the main thread.
    fun film(c: Context, v: Xtream.Vod) = !isOn(c) || isKidsCategory(Xtream.vodCategories(c)[v.category].orEmpty())
    fun series(c: Context, s: Xtream.Series) = !isOn(c) || isKidsCategory(Xtream.seriesCategories(c)[s.category].orEmpty())
    fun channel(c: Context, l: Xtream.Live) = !isOn(c) || isKidsCategory(Xtream.liveCategories(c)[l.category].orEmpty())

    /** The apps a Kids profile sees: the ones chosen for its bar (all of them until some are chosen). */
    fun apps(c: Context, all: List<AppEntry>): List<AppEntry> {
        val chosen = if (isOn(c)) ProfileManager.getDockOrder(c) else return all
        return if (chosen.isEmpty()) all else all.filter { it.packageName in chosen }
    }

    /** Adding, renaming or removing people, or changing account, is a way out of a Kids profile too: PIN first. */
    fun guard(activity: Activity, then: () -> Unit) {
        val pin = Prefs.string(activity, "settings_pin")
        if (!isOn(activity) || pin == null) { then(); return }
        val d = GlassDialog(activity).title("Enter PIN").message("${ProfileManager.getActiveProfile(activity)} is a Kids profile. Enter the PIN to change people or accounts.").input("PIN", secret = true)
        d.button("Continue", GlassDialog.Style.BOLD) {
            if (d.inputText.filter { it.isDigit() } == pin) then() else GlassUi.toast(activity, "That PIN isn’t right")
        }
        d.button("Cancel").show()
    }

    /** Switching away from a Kids profile needs the PIN; anything else goes straight through. */
    fun guardLeave(activity: Activity, to: String, then: () -> Unit) {
        val from = ProfileManager.getActiveProfile(activity)
        if (from == to || !isOn(activity) || isKidsProfile(activity, to)) { then(); return }
        val pin = Prefs.string(activity, "settings_pin")
        if (pin == null) { then(); return }
        val d = GlassDialog(activity).title("Enter PIN").message("$from is a Kids profile. Enter the PIN to switch to $to.").input("PIN", secret = true)
        d.button("Switch", GlassDialog.Style.BOLD) {
            if (d.inputText.filter { it.isDigit() } == pin) then() else GlassUi.toast(activity, "That PIN isn’t right")
        }
        d.button("Cancel").show()
    }
}
