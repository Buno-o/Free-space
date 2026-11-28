package com.buno.freespace

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.util.concurrent.TimeUnit

object Root {
    /** Roda um comando como root. Retorna true se o su existir e o comando terminar com 0. */
    fun run(cmd: String, timeoutSec: Long = 60): Boolean {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            if (Build.VERSION.SDK_INT >= 26) {
                if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) { p.destroy(); return false }
                p.exitValue() == 0
            } else {
                p.waitFor() == 0
            }
        } catch (e: Exception) {
            false
        }
    }

    fun available(): Boolean = run("id", 20)
}

object Cleaner {

    /** Limpa o cache do proprio Free Space (sempre funciona). */
    fun clearOwnCache(ctx: Context) {
        try { ctx.cacheDir.deleteRecursively() } catch (e: Exception) {}
        try { ctx.externalCacheDir?.deleteRecursively() } catch (e: Exception) {}
    }

    /** Modo root: limpa o cache de todos os apps de uma vez so. */
    fun clearAllCacheRoot(): Boolean {
        val cmd = "pm trim-caches 999999G; " +
            "rm -rf /data/data/*/cache/* /data/user/*/*/cache/* " +
            "/sdcard/Android/data/*/cache/* /storage/emulated/*/Android/data/*/cache/* 2>/dev/null; true"
        return Root.run(cmd, 180)
    }

    /**
     * Android 4.1 a 5.1 sem root: pede ao sistema para liberar todo o cache de todos
     * os apps (PackageManager.freeStorageAndNotify oculto).
     */
    fun clearAllCacheLegacy(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 23) return false
        return try {
            val pm = ctx.packageManager
            val observerClass = Class.forName("android.content.pm.IPackageDataObserver")
            val m = pm.javaClass.getMethod("freeStorageAndNotify", java.lang.Long.TYPE, observerClass)
            // Pede uma quantidade absurda de espaco: o sistema apaga TODO o cache
            m.invoke(pm, Long.MAX_VALUE - 1, null)
            Thread.sleep(2500)
            true
        } catch (e: Throwable) {
            false
        }
    }

    fun canClearLegacy(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 23 &&
            ctx.checkCallingOrSelfPermission("android.permission.CLEAR_APP_CACHE") == PackageManager.PERMISSION_GRANTED

    // ---------------- RAM ----------------

    data class Ram(val availBytes: Long, val totalBytes: Long) {
        val usedPercent: Int get() = if (totalBytes <= 0) 0 else (((totalBytes - availBytes) * 100) / totalBytes).toInt()
    }

    fun ram(ctx: Context): Ram {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return Ram(mi.availMem, mi.totalMem)
    }

    /** Encerra os processos em segundo plano de todos os apps. */
    fun killBackground(ctx: Context): Int {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        var n = 0
        for (ai in CacheScanner.installedApps(ctx)) {
            if (ai.packageName == ctx.packageName) continue
            try { am.killBackgroundProcesses(ai.packageName); n++ } catch (e: Exception) {}
        }
        return n
    }

    /** Modo root: fecha tudo em segundo plano e solta o cache de memoria do kernel. */
    fun clearRamRoot(): Boolean =
        Root.run("am kill-all; sync; echo 3 > /proc/sys/vm/drop_caches; true", 60)
}
