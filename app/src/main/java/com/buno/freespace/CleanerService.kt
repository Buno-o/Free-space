package com.buno.freespace

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.text.Normalizer

/**
 * Servico de acessibilidade que "aperta os botoes" por voce:
 *  - Cache: abre Info do app -> Armazenamento -> Limpar cache, app por app.
 *  - RAM: abre a tela de Recentes e toca em "Fechar tudo".
 * Ele NUNCA toca em "Limpar dados"/"Limpar armazenamento".
 */
class CleanerService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: CleanerService? = null
            private set

        const val EXTRA_DONE = "freespace_done"
        const val EXTRA_CLEARED = "freespace_cleared"
        const val EXTRA_TOTAL = "freespace_total"

        fun isEnabled(ctx: Context): Boolean {
            val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?: return false
            val me = ComponentName(ctx, CleanerService::class.java)
            return s.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        private fun n(s: String): String =
            Normalizer.normalize(s.lowercase().trim(), Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
                .replace(Regex("\\s+"), " ")

        private val STORAGE = setOf(
            "armazenamento", "armazenamento e cache", "uso de armazenamento", "armazenamento usado",
            "storage", "storage & cache", "storage and cache", "storage usage", "storage used",
            "almacenamiento", "almacenamiento y cache", "uso del almacenamiento", "uso de almacenamiento",
            "stockage", "stockage et cache", "speicher", "speicher und cache", "speicherplatz",
            "memoria di archiviazione", "spazio di archiviazione"
        ).map { n(it) }.toSet()

        private val CLEAR_CACHE = setOf(
            "limpar cache", "limpar o cache", "limpar memoria cache", "apagar cache", "excluir cache",
            "clear cache", "delete cache", "borrar cache", "borrar la cache", "eliminar cache",
            "vaciar cache", "limpiar cache", "effacer le cache", "vider le cache", "cache leeren",
            "svuota cache", "cancella cache"
        ).map { n(it) }.toSet()

        private val CLOSE_ALL = setOf(
            "fechar tudo", "fechar todos", "fechar todas", "limpar tudo", "limpar todos", "encerrar tudo",
            "clear all", "close all", "dismiss all", "cerrar todo", "cerrar todas", "borrar todo",
            "limpiar todo", "tout effacer", "tout fermer", "alle schließen", "alle schliessen",
            "alle loschen", "chiudi tutto", "cancella tutto"
        ).map { n(it) }.toSet()

        /** Palavras que indicam "dados do app" — nunca clicar nelas. */
        private val FORBIDDEN = listOf("dados", "data", "datos", "donnees", "daten", "dati", "armazenamento", "storage")
    }

    private enum class Step { IDLE, INFO, STORAGE, AFTER_CLICK, RECENTS, AFTER_RECENTS }

    private val h = Handler(Looper.getMainLooper())
    private var step = Step.IDLE
    private var stepStart = 0L
    private var scrolls = 0
    private var queue = ArrayDeque<String>()
    private var total = 0
    private var index = 0
    private var cleared = 0
    private var cancelled = false
    private var job = ""

    private var overlay: View? = null
    private var overlayText: TextView? = null

    val busy: Boolean get() = step != Step.IDLE

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        instance = null
        removeOverlay()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { /* usamos polling */ }

    override fun onInterrupt() {}

    // ======================= API publica =======================

    fun startCacheClean(packages: List<String>) {
        if (busy) return
        job = "cache"
        queue = ArrayDeque(packages)
        total = packages.size
        index = 0
        cleared = 0
        cancelled = false
        showOverlay()
        nextApp()
    }

    fun startRamClean() {
        if (busy) return
        job = "ram"
        cancelled = false
        showOverlay()
        setOverlay("Fechando apps em segundo plano…")
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        go(Step.RECENTS, 900)
    }

    fun cancel() { cancelled = true }

    // ======================= Maquina de estados =======================

    private val tick = Runnable { onTick() }

    private fun schedule(ms: Long) {
        h.removeCallbacks(tick)
        h.postDelayed(tick, ms)
    }

    private fun go(s: Step, delay: Long = 250) {
        step = s
        stepStart = SystemClock.uptimeMillis()
        scrolls = 0
        schedule(delay)
    }

    private fun nextApp() {
        if (cancelled || queue.isEmpty()) { finish(); return }
        val pkg = queue.removeFirst()
        index++
        setOverlay("Limpando cache  $index / $total")
        try {
            val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
            i.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
            startActivity(i)
            go(Step.INFO, 700)
        } catch (e: Exception) {
            h.post { nextApp() }
        }
    }

    private fun onTick() {
        if (step == Step.IDLE) return
        if (cancelled && (step == Step.INFO || step == Step.STORAGE || step == Step.AFTER_CLICK)) { finish(); return }
        val elapsed = SystemClock.uptimeMillis() - stepStart
        val root: AccessibilityNodeInfo? = try { rootInActiveWindow } catch (e: Exception) { null }
        val usable = root != null && root.packageName?.toString() != packageName

        when (step) {
            Step.INFO -> {
                if (elapsed > 7000) { nextApp(); return }
                if (usable) {
                    // Android antigo: o botao "Limpar cache" ja fica na tela de Info do app
                    val clear = findClearCache(root!!)
                    if (clear != null) { pressClear(clear); return }
                    val st = find(root, STORAGE)
                    if (st != null && click(st)) { go(Step.STORAGE, 500); return }
                    if (elapsed > 1200 && scrolls < 8) { scroll(root, true); scrolls++ }
                }
            }
            Step.STORAGE -> {
                if (elapsed > 6000) { nextApp(); return }
                if (usable) {
                    val clear = findClearCache(root!!)
                    if (clear != null) { pressClear(clear); return }
                    if (elapsed > 1500 && scrolls < 5) { scroll(root, true); scrolls++ }
                }
            }
            Step.AFTER_CLICK -> {
                // Alguns aparelhos pedem confirmacao para limpar o cache
                if (usable && elapsed < 1200) confirmCacheDialog(root!!)
                if (elapsed > 450) { nextApp(); return }
            }
            Step.RECENTS -> {
                if (cancelled || elapsed > 5000) {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    finish(); return
                }
                if (root != null) {
                    val btn = find(root, CLOSE_ALL)
                    if (btn != null && click(btn)) { go(Step.AFTER_RECENTS, 900); return }
                    // Pixel: o "Limpar tudo" fica no fim da lista; tenta rolar nos dois sentidos
                    if (elapsed > 700 && scrolls < 12) { scroll(root, scrolls % 4 < 2); scrolls++ }
                }
            }
            Step.AFTER_RECENTS -> {
                if (elapsed > 600) { finish(); return }
            }
            Step.IDLE -> return
        }
        schedule(250)
    }

    private fun pressClear(node: AccessibilityNodeInfo) {
        val target = clickable(node) ?: node
        if (target.isEnabled && node.isEnabled) {
            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) cleared++
        }
        go(Step.AFTER_CLICK, 300)
    }

    private fun confirmCacheDialog(root: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 18) return
        val texts = StringBuilder()
        collectText(root, texts, 0)
        val all = n(texts.toString())
        if (!all.contains("cache")) return
        if (FORBIDDEN.take(6).any { all.contains("limpar $it") || all.contains("clear $it") }) return
        val ok = root.findAccessibilityNodeInfosByViewId("android:id/button1")
        ok?.firstOrNull()?.let { if (it.isEnabled) it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
    }

    private fun finish() {
        val doneJob = job
        step = Step.IDLE
        h.removeCallbacks(tick)
        removeOverlay()
        try {
            val i = Intent(this, MainActivity::class.java)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            i.putExtra(EXTRA_DONE, doneJob)
            i.putExtra(EXTRA_CLEARED, cleared)
            i.putExtra(EXTRA_TOTAL, total)
            startActivity(i)
        } catch (e: Exception) {}
    }

    // ======================= Busca de nos =======================

    private fun matches(raw: CharSequence?, set: Set<String>): Boolean {
        if (raw.isNullOrEmpty()) return false
        return set.contains(n(raw.toString()))
    }

    private fun find(root: AccessibilityNodeInfo, set: Set<String>): AccessibilityNodeInfo? {
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var c = 0
        while (q.isNotEmpty() && c < 3000) {
            val node = q.removeFirst()
            c++
            if ((matches(node.text, set) || matches(node.contentDescription, set)) && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { q.add(it) }
        }
        return null
    }

    private fun findClearCache(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val exact = find(root, CLEAR_CACHE)
        if (exact != null) return exact
        // Variantes tipo "Limpar cache (12 MB)"
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var c = 0
        while (q.isNotEmpty() && c < 3000) {
            val node = q.removeFirst()
            c++
            val t = node.text?.toString()
            if (t != null && t.length < 40) {
                val s = n(t)
                if (CLEAR_CACHE.any { s.startsWith(it) } && FORBIDDEN.none { s.contains(it) } && node.isVisibleToUser) return node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { q.add(it) }
        }
        return null
    }

    private fun collectText(node: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 30 || sb.length > 4000) return
        node.text?.let { sb.append(it).append(' ') }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collectText(it, sb, depth + 1) }
    }

    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var x: AccessibilityNodeInfo? = node
        var guard = 0
        while (x != null && !x.isClickable && guard < 12) { x = x.parent; guard++ }
        return if (x != null && x.isClickable) x else null
    }

    private fun click(node: AccessibilityNodeInfo): Boolean {
        val c = clickable(node) ?: return false
        return c.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun scroll(root: AccessibilityNodeInfo, forward: Boolean) {
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var c = 0
        while (q.isNotEmpty() && c < 2000) {
            val node = q.removeFirst()
            c++
            if (node.isScrollable) {
                node.performAction(
                    if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                )
                return
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { q.add(it) }
        }
    }

    // ======================= Overlay de progresso =======================

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun showOverlay() {
        if (Build.VERSION.SDK_INT < 22 || overlay != null) return
        try {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val box = LinearLayout(this)
            box.orientation = LinearLayout.HORIZONTAL
            box.gravity = Gravity.CENTER_VERTICAL
            box.setBackgroundColor(Color.parseColor("#E6101820"))
            box.setPadding(dp(16), dp(10), dp(10), dp(10))
            val tv = TextView(this)
            tv.setTextColor(Color.WHITE)
            tv.textSize = 15f
            tv.text = "Free Space trabalhando…"
            box.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val stop = Button(this)
            stop.text = "Parar"
            stop.setOnClickListener { cancel(); setOverlay("Parando…") }
            box.addView(stop)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.BOTTOM
            wm.addView(box, lp)
            overlay = box
            overlayText = tv
        } catch (e: Exception) {
            overlay = null
        }
    }

    private fun setOverlay(text: String) { overlayText?.text = text }

    private fun removeOverlay() {
        val v = overlay ?: return
        try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (e: Exception) {}
        overlay = null
        overlayText = null
    }
}
