package com.morgan.minimallauncher

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences

/** A stand-in TV for tests: settings kept in memory, nothing else. */
class FakeTv : ContextWrapper(null) {
    private val files = HashMap<String, Memory>()
    override fun getApplicationContext(): Context = this
    private val cache by lazy { java.nio.file.Files.createTempDirectory("tv").toFile().apply { deleteOnExit() } }
    override fun getCacheDir(): java.io.File = cache
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = files.getOrPut(name.orEmpty()) { Memory() }

    class Memory : SharedPreferences {
        val m = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(m)
        override fun getString(k: String?, d: String?) = m[k] as String? ?: d
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(k: String?, d: MutableSet<String>?) = m[k] as MutableSet<String>? ?: d
        override fun getInt(k: String?, d: Int) = m[k] as Int? ?: d
        override fun getLong(k: String?, d: Long) = m[k] as Long? ?: d
        override fun getFloat(k: String?, d: Float) = m[k] as Float? ?: d
        override fun getBoolean(k: String?, d: Boolean) = m[k] as Boolean? ?: d
        override fun contains(k: String?) = k in m
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private fun put(k: String?, v: Any?) = apply { if (v == null) m.remove(k) else m[k!!] = v }
            override fun putString(k: String?, v: String?) = put(k, v)
            override fun putStringSet(k: String?, v: MutableSet<String>?) = put(k, v?.toMutableSet())
            override fun putInt(k: String?, v: Int) = put(k, v)
            override fun putLong(k: String?, v: Long) = put(k, v)
            override fun putFloat(k: String?, v: Float) = put(k, v)
            override fun putBoolean(k: String?, v: Boolean) = put(k, v)
            override fun remove(k: String?) = put(k, null)
            override fun clear() = apply { m.clear() }
            override fun commit() = true
            override fun apply() {}
        }
    }
}
