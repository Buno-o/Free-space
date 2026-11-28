package com.buno.freespace

import android.content.Context
import android.content.SharedPreferences
import android.text.format.Formatter

class Prefs(ctx: Context) {
    private val sp: SharedPreferences = ctx.getSharedPreferences("freespace", Context.MODE_PRIVATE)

    var rootMode: Boolean
        get() = sp.getBoolean("root", false)
        set(v) { sp.edit().putBoolean("root", v).apply() }

    var closeRecents: Boolean
        get() = sp.getBoolean("recents", true)
        set(v) { sp.edit().putBoolean("recents", v).apply() }

    var includeSystem: Boolean
        get() = sp.getBoolean("system", true)
        set(v) { sp.edit().putBoolean("system", v).apply() }

    var lastTotal: Long
        get() = sp.getLong("lastTotal", -1)
        set(v) { sp.edit().putLong("lastTotal", v).apply() }

    var lastApps: Int
        get() = sp.getInt("lastApps", 0)
        set(v) { sp.edit().putInt("lastApps", v).apply() }

    var lastScanTime: Long
        get() = sp.getLong("lastTime", 0)
        set(v) { sp.edit().putLong("lastTime", v).apply() }

    /** Cache total antes da ultima limpeza (para mostrar quanto foi liberado). */
    var beforeClean: Long
        get() = sp.getLong("before", -1)
        set(v) { sp.edit().putLong("before", v).apply() }

    var ramBefore: Long
        get() = sp.getLong("ramBefore", -1)
        set(v) { sp.edit().putLong("ramBefore", v).apply() }

    var lastUpdateCheck: Long
        get() = sp.getLong("updCheck", 0)
        set(v) { sp.edit().putLong("updCheck", v).apply() }

    var updateTag: String
        get() = sp.getString("updTag", "") ?: ""
        set(v) { sp.edit().putString("updTag", v).apply() }

    var updateUrl: String
        get() = sp.getString("updUrl", "") ?: ""
        set(v) { sp.edit().putString("updUrl", v).apply() }

    var notifiedTag: String
        get() = sp.getString("updNotified", "") ?: ""
        set(v) { sp.edit().putString("updNotified", v).apply() }

    fun saveScan(r: ScanResult) {
        sp.edit()
            .putLong("lastTotal", r.totalBytes)
            .putInt("lastApps", r.appsWithCache)
            .putLong("lastTime", System.currentTimeMillis())
            .apply()
    }
}

fun Context.size(bytes: Long): String = Formatter.formatShortFileSize(this, if (bytes < 0) 0 else bytes)
