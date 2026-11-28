package com.buno.freespace

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs

    private lateinit var cacheTotal: TextView
    private lateinit var cacheSub: TextView
    private lateinit var cacheMode: TextView
    private lateinit var ramText: TextView
    private lateinit var ramBar: ProgressBar
    private lateinit var result: TextView
    private lateinit var usageStatus: TextView
    private lateinit var accStatus: TextView
    private lateinit var accHint: TextView
    private lateinit var appList: LinearLayout
    private lateinit var btnCache: Button
    private lateinit var btnRam: Button
    private lateinit var swRoot: Switch
    private lateinit var swRecents: Switch
    private lateinit var swSystem: Switch

    @Volatile private var scanning = false
    @Volatile private var working = false
    private var lastScan: ScanResult? = null
    private var pendingAutoClean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        cacheTotal = findViewById(R.id.cache_total)
        cacheSub = findViewById(R.id.cache_sub)
        cacheMode = findViewById(R.id.cache_mode)
        ramText = findViewById(R.id.ram_text)
        ramBar = findViewById(R.id.ram_bar)
        result = findViewById(R.id.result)
        usageStatus = findViewById(R.id.usage_status)
        accStatus = findViewById(R.id.acc_status)
        accHint = findViewById(R.id.acc_hint)
        appList = findViewById(R.id.app_list)
        btnCache = findViewById(R.id.btn_cache)
        btnRam = findViewById(R.id.btn_ram)
        swRoot = findViewById(R.id.sw_root)
        swRecents = findViewById(R.id.sw_recents)
        swSystem = findViewById(R.id.sw_system)

        findViewById<TextView>(R.id.device).text =
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}"

        if (!CacheScanner.needsUsageAccess()) findViewById<View>(R.id.row_usage).visibility = View.GONE

        btnCache.setOnClickListener { cleanCache() }
        btnRam.setOnClickListener { cleanRam() }
        findViewById<Button>(R.id.btn_usage).setOnClickListener { openUsageAccess() }
        findViewById<Button>(R.id.btn_acc).setOnClickListener { askAccessibility() }

        swRoot.isChecked = prefs.rootMode
        swRecents.isChecked = prefs.closeRecents
        swSystem.isChecked = prefs.includeSystem
        swRoot.setOnCheckedChangeListener { _, on -> onRootToggle(on) }
        swRecents.setOnCheckedChangeListener { _, on -> prefs.closeRecents = on }
        swSystem.setOnCheckedChangeListener { _, on -> prefs.includeSystem = on }

        findViewById<TextView>(R.id.version).text = "Versão ${Updater.currentVersion(this)} · github.com/${Updater.REPO}"
        findViewById<Button>(R.id.btn_update).setOnClickListener { manualUpdateCheck() }
        Updater.schedule(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 7)
        }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        updateRam()
        if (!working) scan()
        showUpdateBanner()
        Updater.checkIfDue(this) { ui.post { showUpdateBanner() } }
    }

    // ======================= Atualizacao =======================

    private fun showUpdateBanner() {
        val banner = findViewById<TextView>(R.id.update_banner)
        val up = Updater.pending(this)
        if (up == null) { banner.visibility = View.GONE; return }
        banner.visibility = View.VISIBLE
        banner.text = "⬇️ Nova versão ${up.first} disponível. Toque para baixar."
        banner.setOnClickListener { Updater.openDownload(this, up.second) }
    }

    private fun manualUpdateCheck() {
        Toast.makeText(this, "Verificando…", Toast.LENGTH_SHORT).show()
        Updater.checkIfDue(this, force = true) { rel ->
            ui.post {
                showUpdateBanner()
                if (rel != null) {
                    AlertDialog.Builder(this)
                        .setTitle("Versão ${rel.version} disponível")
                        .setMessage(rel.notes.ifEmpty { "Há uma versão nova do Free Space." })
                        .setPositiveButton("Baixar") { _, _ -> Updater.openDownload(this, rel.downloadUrl) }
                        .setNegativeButton("Depois", null)
                        .show()
                } else {
                    Toast.makeText(this, "Você já está na versão mais nova (ou sem internet)", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ======================= Intents (widget / servico) =======================

    private fun handleIntent(i: Intent?) {
        if (i == null) return
        if (i.getBooleanExtra(CacheWidget.EXTRA_AUTO_CLEAN, false)) {
            i.removeExtra(CacheWidget.EXTRA_AUTO_CLEAN)
            pendingAutoClean = true
        }
        when (i.getStringExtra(CleanerService.EXTRA_DONE)) {
            "cache" -> {
                val cleared = i.getIntExtra(CleanerService.EXTRA_CLEARED, 0)
                i.removeExtra(CleanerService.EXTRA_DONE)
                working = false
                setButtons(true)
                scan { after -> showCacheResult(after, "Cache limpo em $cleared apps.") }
            }
            "ram" -> {
                i.removeExtra(CleanerService.EXTRA_DONE)
                ui.postDelayed({ finishRam() }, 800)
            }
        }
    }

    // ======================= Status =======================

    private fun refreshStatus() {
        val usage = CacheScanner.hasUsageAccess(this)
        usageStatus.text = if (usage) "✅ Acesso ao uso: permitido" else "⚠️ Acesso ao uso: necessário para ver o cache"
        findViewById<Button>(R.id.btn_usage).visibility = if (usage) View.GONE else View.VISIBLE

        val acc = CleanerService.isEnabled(this)
        accStatus.text = if (acc) "✅ Limpeza automática: ativa" else "⚠️ Limpeza automática (acessibilidade): desligada"
        findViewById<Button>(R.id.btn_acc).text = if (acc) "Abrir" else "Ativar"
        if (!acc && Build.VERSION.SDK_INT >= 33) {
            accHint.visibility = View.VISIBLE
            accHint.text = "Se o Free Space aparecer cinza na Acessibilidade: abra Info do app → menu ⋮ → \"Permitir configurações restritas\" e tente de novo."
        } else accHint.visibility = View.GONE

        cacheMode.text = when {
            prefs.rootMode -> "Modo: root (instantâneo)"
            Cleaner.canClearLegacy(this) -> "Modo: direto do sistema (Android ${Build.VERSION.RELEASE}, sem root)"
            acc -> "Modo: automático por acessibilidade (abre cada app sozinho)"
            else -> "Ative a limpeza automática abaixo para limpar todos os apps"
        }
    }

    private fun updateRam() {
        val r = Cleaner.ram(this)
        ramText.text = "${size(r.availBytes)} livres de ${size(r.totalBytes)} (${r.usedPercent}% em uso)"
        ramBar.progress = r.usedPercent
    }

    private fun setButtons(enabled: Boolean) {
        btnCache.isEnabled = enabled
        btnRam.isEnabled = enabled
    }

    private fun showResult(text: String, color: Int = Color.parseColor("#3DDC97")) {
        result.visibility = View.VISIBLE
        result.setTextColor(color)
        result.text = text
    }

    // ======================= Escanear =======================

    private fun scan(done: ((ScanResult) -> Unit)? = null) {
        if (scanning) return
        scanning = true
        cacheSub.text = "Calculando…"
        Thread {
            val r = try { CacheScanner.scan(this) } catch (e: Exception) { ScanResult(emptyList(), 0) }
            if (CacheScanner.hasUsageAccess(this)) prefs.saveScan(r)
            ui.post {
                scanning = false
                lastScan = r
                showScan(r)
                CacheWidget.render(this)
                done?.invoke(r)
                if (pendingAutoClean) { pendingAutoClean = false; cleanCache() }
            }
        }.start()
    }

    private fun showScan(r: ScanResult) {
        if (!CacheScanner.hasUsageAccess(this)) {
            cacheTotal.text = "—"
            cacheSub.text = "Dê o \"Acesso ao uso\" para ver o tamanho do cache"
        } else {
            cacheTotal.text = size(r.totalBytes)
            cacheSub.text = "${r.appsWithCache} apps com cache · ${r.apps.size} apps instalados"
        }
        val color = when {
            r.totalBytes >= 2L * 1024 * 1024 * 1024 -> Color.parseColor("#FF5A5F")
            r.totalBytes >= 500L * 1024 * 1024 -> Color.parseColor("#FFC24B")
            else -> Color.parseColor("#3DDC97")
        }
        cacheTotal.setTextColor(color)
        fillList(r)
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun fillList(r: ScanResult) {
        appList.removeAllViews()
        val items = r.apps.filter { it.cacheBytes > 0 }.take(150)
        if (items.isEmpty()) {
            val tv = TextView(this)
            tv.text = if (CacheScanner.hasUsageAccess(this)) "Nenhum app com cache 🎉" else "Sem permissão para ler o cache."
            tv.setTextColor(Color.parseColor("#9FB0C0"))
            tv.setPadding(dp(8), dp(12), dp(8), dp(12))
            appList.addView(tv)
            return
        }
        val max = items.first().cacheBytes.coerceAtLeast(1)
        for (a in items) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(6), dp(6), dp(6), dp(6))

            val icon = ImageView(this)
            try { icon.setImageDrawable(packageManager.getApplicationIcon(a.pkg)) } catch (e: Exception) {}
            row.addView(icon, LinearLayout.LayoutParams(dp(32), dp(32)))

            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.setPadding(dp(10), 0, dp(8), 0)
            val name = TextView(this)
            name.text = a.label
            name.setTextColor(Color.WHITE)
            name.textSize = 14f
            name.setSingleLine(true)
            col.addView(name)
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 1000
            bar.progress = ((a.cacheBytes * 1000) / max).toInt().coerceAtLeast(8)
            col.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(5)))
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val sz = TextView(this)
            sz.text = size(a.cacheBytes)
            sz.setTextColor(Color.parseColor("#9FB0C0"))
            sz.textSize = 13f
            row.addView(sz)

            row.setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.pkg}")))
                } catch (e: Exception) {}
            }
            appList.addView(row)
        }
    }

    // ======================= Limpar CACHE =======================

    private fun cleanCache() {
        if (working) return
        if (scanning) { pendingAutoClean = true; return }
        val before = lastScan?.totalBytes ?: prefs.lastTotal
        prefs.beforeClean = before
        Cleaner.clearOwnCache(this)

        when {
            prefs.rootMode -> runDirect("Limpando o cache de todos os apps (root)…") { Cleaner.clearAllCacheRoot() }
            Cleaner.canClearLegacy(this) -> runDirect("Limpando o cache de todos os apps…") { Cleaner.clearAllCacheLegacy(this) }
            CleanerService.isEnabled(this) -> {
                val svc = CleanerService.instance
                if (svc == null) {
                    showResult("A limpeza automática está ligada mas não respondeu. Desligue e ligue de novo em Acessibilidade.", Color.parseColor("#FFC24B"))
                    return
                }
                val pkgs = targetPackages()
                if (pkgs.isEmpty()) { showResult("Nenhum app com cache para limpar 🎉"); return }
                working = true
                setButtons(false)
                showResult("Limpando ${pkgs.size} apps… não mexa no celular até terminar.", Color.WHITE)
                svc.startCacheClean(pkgs)
            }
            else -> askAccessibility()
        }
    }

    /** Apps que vao ser limpos pelo modo acessibilidade (maiores primeiro). */
    private fun targetPackages(): List<String> {
        val r = lastScan
        val hasSizes = CacheScanner.hasUsageAccess(this) && r != null && r.apps.isNotEmpty()
        val list = if (hasSizes) {
            r!!.apps.filter { it.cacheBytes > 16 * 1024 }
        } else {
            // Sem acesso ao uso nao da para saber quem tem cache: limpa todos
            (r?.apps ?: emptyList())
        }
        return list
            .filter { it.pkg != packageName }
            .filter { prefs.includeSystem || !it.isSystem }
            .map { it.pkg }
    }

    private fun runDirect(msg: String, action: () -> Boolean) {
        working = true
        setButtons(false)
        showResult(msg, Color.WHITE)
        Thread {
            val ok = action()
            ui.post {
                working = false
                setButtons(true)
                if (!ok && prefs.rootMode) {
                    showResult("O root não respondeu. Confira se o app tem permissão no Magisk/KernelSU.", Color.parseColor("#FF5A5F"))
                } else {
                    scan { after -> showCacheResult(after, "Cache de todos os apps limpo.") }
                }
            }
        }.start()
    }

    private fun showCacheResult(after: ScanResult, head: String) {
        val before = prefs.beforeClean
        if (before > 0 && CacheScanner.hasUsageAccess(this)) {
            val freed = (before - after.totalBytes).coerceAtLeast(0)
            showResult("$head\nLiberado: ${size(freed)}  (${size(before)} → ${size(after.totalBytes)})")
        } else {
            showResult(head)
        }
    }

    // ======================= Limpar RAM =======================

    private fun cleanRam() {
        if (working) return
        working = true
        setButtons(false)
        prefs.ramBefore = Cleaner.ram(this).availBytes
        showResult("Liberando RAM…", Color.WHITE)
        Thread {
            Cleaner.killBackground(this)
            if (prefs.rootMode) Cleaner.clearRamRoot()
            try { Thread.sleep(1200) } catch (e: InterruptedException) {}
            ui.post {
                val svc = CleanerService.instance
                if (!prefs.rootMode && prefs.closeRecents && svc != null && !svc.busy) {
                    svc.startRamClean() // volta pelo onNewIntent
                } else {
                    finishRam()
                }
            }
        }.start()
    }

    private fun finishRam() {
        working = false
        setButtons(true)
        val before = prefs.ramBefore
        val now = Cleaner.ram(this)
        updateRam()
        CacheWidget.render(this)
        val freed = now.availBytes - before
        if (freed > 8L * 1024 * 1024) {
            showResult("RAM liberada: ${size(freed)}\nAgora: ${size(now.availBytes)} livres")
        } else {
            val extra = if (Build.VERSION.SDK_INT >= 34 && !prefs.rootMode && CleanerService.instance == null)
                "\nNo Android 14+ só o root ou a limpeza automática (Recentes) conseguem fechar outros apps."
            else ""
            showResult("A RAM já estava otimizada (${size(now.availBytes)} livres).$extra", Color.parseColor("#FFC24B"))
        }
    }

    // ======================= Permissoes =======================

    private fun openUsageAccess() {
        if (Build.VERSION.SDK_INT < 21) return
        try {
            val i = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            if (Build.VERSION.SDK_INT >= 29) i.data = Uri.parse("package:$packageName")
            startActivity(i)
        } catch (e: Exception) {
            try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (e2: Exception) {
                Toast.makeText(this, "Abra Configurações → Apps → Acesso especial → Acesso ao uso", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun askAccessibility() {
        if (CleanerService.isEnabled(this)) { openAccessibility(); return }
        val b = AlertDialog.Builder(this)
            .setTitle("Ativar limpeza automática")
            .setMessage(
                "Desde o Android 6 o sistema não deixa nenhum app apagar o cache dos outros direto (só com root).\n\n" +
                    "Para limpar TODOS os apps num botão, o Free Space usa a Acessibilidade: ele abre a tela de cada app " +
                    "e toca em \"Limpar cache\" por você, bem rápido. Ele nunca toca em \"Limpar dados\" e não lê nem envia nada.\n\n" +
                    "Na próxima tela, toque em \"Free Space – limpeza automática\" e ative."
            )
            .setPositiveButton("Abrir Acessibilidade") { _, _ -> openAccessibility() }
            .setNegativeButton("Agora não", null)
        if (Build.VERSION.SDK_INT >= 33) {
            b.setNeutralButton("Configurações restritas") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    Toast.makeText(this, "Toque no ⋮ (canto superior) → Permitir configurações restritas", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {}
            }
        }
        b.show()
    }

    private fun openAccessibility() {
        try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (e: Exception) {}
    }

    private fun onRootToggle(on: Boolean) {
        if (!on) { prefs.rootMode = false; refreshStatus(); return }
        Toast.makeText(this, "Testando root… aceite o pedido do Magisk/KernelSU", Toast.LENGTH_SHORT).show()
        Thread {
            val ok = Root.available()
            ui.post {
                prefs.rootMode = ok
                if (!ok) {
                    swRoot.setOnCheckedChangeListener(null)
                    swRoot.isChecked = false
                    swRoot.setOnCheckedChangeListener { _, v -> onRootToggle(v) }
                    Toast.makeText(this, "Root não encontrado neste aparelho", Toast.LENGTH_LONG).show()
                }
                refreshStatus()
            }
        }.start()
    }
}
