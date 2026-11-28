package com.buno.freespace

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PackageStats
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class AppCache(
    val pkg: String,
    val label: String,
    val cacheBytes: Long,
    val isSystem: Boolean
)

data class ScanResult(val apps: List<AppCache>, val totalBytes: Long) {
    val appsWithCache: Int get() = apps.count { it.cacheBytes > 0 }
}

/**
 * Le o tamanho do cache de TODOS os apps instalados.
 *  - Android 8+ (API 26+): StorageStatsManager (precisa de "Acesso ao uso").
 *  - Android 4.1 a 7.1: PackageManager.getPackageSizeInfo (oculto, via reflexao).
 */
object CacheScanner {

    fun needsUsageAccess(): Boolean = Build.VERSION.SDK_INT >= 26

    fun hasUsageAccess(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 26) return true
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    @Suppress("DEPRECATION")
    fun installedApps(ctx: Context): List<ApplicationInfo> =
        try { ctx.packageManager.getInstalledApplications(0) } catch (e: Exception) { emptyList() }

    fun scan(ctx: Context, withLabels: Boolean = true): ScanResult {
        val pm = ctx.packageManager
        val apps = installedApps(ctx)
        val list = ArrayList<AppCache>(apps.size)
        for (ai in apps) {
            val bytes = if (Build.VERSION.SDK_INT >= 26) cacheModern(ctx, ai) else cacheLegacy(pm, ai.packageName)
            if (bytes < 0) continue
            val label = if (withLabels) {
                try { pm.getApplicationLabel(ai).toString() } catch (e: Exception) { ai.packageName }
            } else ai.packageName
            val system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            list.add(AppCache(ai.packageName, label, bytes, system))
        }
        list.sortByDescending { it.cacheBytes }
        return ScanResult(list, list.sumOf { it.cacheBytes })
    }

    // ---------- Android 8+ ----------
    private fun cacheModern(ctx: Context, ai: ApplicationInfo): Long {
        if (Build.VERSION.SDK_INT < 26) return -1
        return try {
            val ssm = ctx.getSystemService(Context.STORAGE_STATS_SERVICE) as StorageStatsManager
            val stats = ssm.queryStatsForPackage(ai.storageUuid, ai.packageName, Process.myUserHandle())
            stats.cacheBytes
        } catch (e: Exception) {
            -1
        }
    }

    // ---------- Android 4.1 a 7.1 ----------
    private const val STATS_DESCRIPTOR = "android.content.pm.IPackageStatsObserver"

    private fun cacheLegacy(pm: PackageManager, pkg: String): Long {
        return try {
            val latch = CountDownLatch(1)
            var result = -1L
            // Binder escrito a mao que imita o IPackageStatsObserver.Stub do sistema
            val binder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    if (code == IBinder.FIRST_CALL_TRANSACTION) {
                        data.enforceInterface(STATS_DESCRIPTOR)
                        if (data.readInt() != 0) {
                            @Suppress("DEPRECATION")
                            val ps = PackageStats.CREATOR.createFromParcel(data)
                            @Suppress("DEPRECATION")
                            result = ps.cacheSize + ps.externalCacheSize
                        }
                        latch.countDown()
                        return true
                    }
                    return super.onTransact(code, data, reply, flags)
                }
            }
            val observerClass = Class.forName(STATS_DESCRIPTOR)
            val observer = Proxy.newProxyInstance(observerClass.classLoader, arrayOf(observerClass)) { _, method, _ ->
                when (method.name) {
                    "asBinder" -> binder
                    "hashCode" -> binder.hashCode()
                    "toString" -> "BunoStatsObserver"
                    "equals" -> false
                    else -> null
                }
            }
            val m = pm.javaClass.getMethod("getPackageSizeInfo", String::class.java, observerClass)
            m.invoke(pm, pkg, observer)
            latch.await(3, TimeUnit.SECONDS)
            result
        } catch (e: Throwable) {
            -1
        }
    }
}
