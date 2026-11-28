package com.buno.freespace

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.widget.RemoteViews
import java.text.DateFormat
import java.util.Date

/**
 * Widget da area de trabalho: mostra o cache total de todos os apps + RAM livre.
 * Atualiza sozinho a cada 30 min (minimo permitido pelo Android), ao abrir o app,
 * depois de cada limpeza e quando voce toca no botao de atualizar.
 */
class CacheWidget : AppWidgetProvider() {

    companion object {
        const val ACTION_REFRESH = "com.buno.freespace.WIDGET_REFRESH"
        const val EXTRA_AUTO_CLEAN = "auto_clean"

        // Acima disso o widget fica amarelo / vermelho
        private const val WARN = 500L * 1024 * 1024
        private const val DANGER = 2L * 1024 * 1024 * 1024

        private fun flags(): Int {
            var f = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= 23) f = f or PendingIntent.FLAG_IMMUTABLE
            return f
        }

        /** Desenha o widget com os ultimos valores salvos (rapido, sem escanear). */
        fun render(ctx: Context, scanning: Boolean = false) {
            val awm = AppWidgetManager.getInstance(ctx)
            val ids = awm.getAppWidgetIds(ComponentName(ctx, CacheWidget::class.java))
            if (ids.isEmpty()) return
            val p = Prefs(ctx)
            val rv = RemoteViews(ctx.packageName, R.layout.widget)

            val hasPerm = CacheScanner.hasUsageAccess(ctx)
            val total = p.lastTotal
            if (!hasPerm) {
                rv.setTextViewText(R.id.w_cache, "—")
                rv.setTextViewText(R.id.w_status, "Toque para dar permissão")
                rv.setTextColor(R.id.w_cache, Color.WHITE)
            } else if (total < 0) {
                rv.setTextViewText(R.id.w_cache, "…")
                rv.setTextViewText(R.id.w_status, "Calculando…")
            } else {
                rv.setTextViewText(R.id.w_cache, ctx.size(total))
                rv.setTextColor(
                    R.id.w_cache,
                    when {
                        total >= DANGER -> Color.parseColor("#FF5A5F")
                        total >= WARN -> Color.parseColor("#FFC24B")
                        else -> Color.parseColor("#3DDC97")
                    }
                )
                val status = when {
                    scanning -> "Atualizando…"
                    total >= DANGER -> "Hora de limpar!"
                    total >= WARN -> "Vale a pena limpar"
                    else -> "Tudo limpo"
                }
                val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(p.lastScanTime))
                rv.setTextViewText(R.id.w_status, "$status · ${p.lastApps} apps · $time")
            }

            val ram = Cleaner.ram(ctx)
            rv.setTextViewText(R.id.w_ram, "RAM livre ${ctx.size(ram.availBytes)} de ${ctx.size(ram.totalBytes)}")
            rv.setProgressBar(R.id.w_ram_bar, 100, ram.usedPercent, false)

            val open = Intent(ctx, MainActivity::class.java)
            rv.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(ctx, 1, open, flags()))

            val clean = Intent(ctx, MainActivity::class.java).putExtra(EXTRA_AUTO_CLEAN, true)
            clean.action = "com.buno.freespace.CLEAN_FROM_WIDGET"
            rv.setOnClickPendingIntent(R.id.w_clean, PendingIntent.getActivity(ctx, 2, clean, flags()))

            val refresh = Intent(ctx, CacheWidget::class.java).setAction(ACTION_REFRESH)
            rv.setOnClickPendingIntent(R.id.w_refresh, PendingIntent.getBroadcast(ctx, 3, refresh, flags()))

            awm.updateAppWidget(ids, rv)
        }

        /** Escaneia em segundo plano e redesenha. */
        fun refreshAsync(ctx: Context, done: (() -> Unit)? = null) {
            val app = ctx.applicationContext
            render(app, scanning = true)
            Thread {
                try {
                    if (CacheScanner.hasUsageAccess(app)) {
                        Prefs(app).saveScan(CacheScanner.scan(app, withLabels = false))
                    }
                } catch (e: Exception) {
                }
                try { render(app) } catch (e: Exception) {}
                done?.invoke()
            }.start()
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Updater.checkIfDue(context)
        val pending = goAsync()
        refreshAsync(context) { pending.finish() }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_REFRESH) {
            val pending = goAsync()
            refreshAsync(context) { pending.finish() }
            return
        }
        super.onReceive(context, intent)
    }
}
