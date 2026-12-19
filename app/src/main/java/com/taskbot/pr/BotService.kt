package com.taskbot.pr

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Service d'accessibilité : lit l'écran du navigateur (pr.social + réseaux sociaux), clique, fait les captures d'écran
 * et affiche la fenêtre du bot par-dessus. La logique du bot (équivalent de platform.js) est dans [Engine].
 */
class BotService : AccessibilityService() {
    companion object {
        @Volatile var instance: BotService? = null
        val BROWSERS = listOf("com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.microsoft.emmx", "org.mozilla.firefox",
            "com.brave.browser", "com.sec.android.app.sbrowser", "com.opera.browser", "com.kiwibrowser.browser", "com.google.android.apps.chrome")
    }

    val ui = Handler(Looper.getMainLooper())
    @Volatile var isRunning = false
    @Volatile var gen = 0
    @Volatile var browserPkg = "com.android.chrome"
    @Volatile var hudBalance = "?"
    @Volatile var hudGain = "0.0000"
    @Volatile var hudTabs = "Onglets : …"
    private var worker: Thread? = null
    lateinit var panel: Panel
    private var lastSnap: Snap? = null

    val sw: Int get() = resources.displayMetrics.widthPixels
    val sh: Int get() = resources.displayMetrics.heightPixels
    fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    fun now() = System.currentTimeMillis()

    // ---------------------------------------------------------------- cycle de vie
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        panel = Panel(this)
        panel.build()
        ui.post(watcher)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        isRunning = false
        ui.removeCallbacks(watcher)
        try { panel.hide() } catch (_: Exception) {}
        instance = null
        super.onDestroy()
    }

    private var lastAuto = 0L
    /** Affiche la fenêtre du bot, rafraîchit les chiffres, relance le bot s'il s'était arrêté sans demande (redémarrage automatique) */
    private val watcher = object : Runnable {
        override fun run() {
            try {
                val pkg = rootInActiveWindow?.packageName?.toString() ?: ""
                if (pkg in BROWSERS) browserPkg = pkg
                if (isRunning || pkg in BROWSERS || pkg == packageName) panel.show() else if (pkg.isNotEmpty()) panel.hide()
                panel.refresh()
                if (!isRunning && Prefs.wantRun(this@BotService) && online() && now() - lastAuto > 4000) {
                    lastAuto = now()
                    val fs = Prefs.firstStart(this@BotService)
                    if (fs > 0 && now() - fs >= Prefs.durMin(this@BotService) * 60000L) Prefs.setWantRun(this@BotService, false)
                    else { status("redémarrage automatique…"); startBot(true) }
                }
            } catch (_: Exception) {}
            ui.postDelayed(this, 1000)
        }
    }

    fun online(): Boolean = try {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val c = cm.getNetworkCapabilities(cm.activeNetwork)
        c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Exception) { true }

    fun status(s: String) {
        Prefs.setLastStatus(this, s)
        ui.post { if (::panel.isInitialized) panel.setStatus(s) }
    }

    // ---------------------------------------------------------------- démarrage / arrêt
    fun startBot(auto: Boolean = false) {
        if (isRunning) return
        val t = now()
        val maxMs = Prefs.durMin(this) * 60000L
        val fs = Prefs.firstStart(this)
        val keep = auto && fs > 0 && t - fs < maxMs          // redémarrage automatique : la durée de 24 h continue
        val st = if (keep) fs else t
        Prefs.setStartedAt(this, st); Prefs.setFirstStart(this, st)
        Prefs.setWantRun(this, true)
        gen++
        isRunning = true
        val e = Engine(this, gen)
        val th = Thread { try { e.run() } catch (x: Throwable) { status("⚠ erreur : " + (x.message ?: x.javaClass.simpleName)) } }
        th.isDaemon = true
        worker = th
        th.start()
        ui.post { panel.refresh() }
    }

    fun stopBot(byUser: Boolean, reason: String = "arrêté") {
        isRunning = false
        if (byUser) Prefs.setWantRun(this, false)
        status(reason)
        ui.post { panel.refresh() }
    }

    fun resetCounters() {
        if (isRunning) { status("arrête le bot avant de remettre à zéro"); return }
        val e = Engine(this, gen)
        val r = e.readBalance(snap())
        Prefs.resetCounters(this, r?.first, r?.second)
        status("compteurs remis à zéro")
        ui.post { panel.refresh() }
    }

    // ---------------------------------------------------------------- instantané de l'écran
    fun sleep(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) {} }

    /** Instantané frais de l'écran (maxAge > 0 : réutilise le précédent s'il est assez récent) */
    @Synchronized fun snap(maxAge: Long = 0): Snap {
        val ls = lastSnap
        if (maxAge > 0 && ls != null && now() - ls.ts < maxAge) return ls
        var s: Snap? = null
        for (i in 0 until 3) {
            val r = try { rootInActiveWindow } catch (_: Exception) { null }
            if (r != null) { s = Ax.snapshot(r, sw, sh); if (!s.empty) break }
            sleep(60)
        }
        val res = s ?: Snap("", emptyList(), sw, sh)
        if (res.pkg in BROWSERS) browserPkg = res.pkg
        lastSnap = res
        return res
    }

    // ---------------------------------------------------------------- gestes et clics
    private fun overPanel(x: Float, y: Float): Boolean = try { panel.contains(x.toInt(), y.toInt()) } catch (_: Exception) { false }

    fun tap(x: Float, y: Float): Boolean {
        val hide = overPanel(x, y)
        if (hide) { panel.setHidden(true); sleep(80) }
        try {
            val path = Path(); path.moveTo(x, y)
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 55)).build()
            val latch = CountDownLatch(1)
            val ok = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { latch.countDown() }
                override fun onCancelled(d: GestureDescription?) { latch.countDown() }
            }, null)
            if (ok) latch.await(2, TimeUnit.SECONDS)
            return ok
        } finally { if (hide) panel.setHidden(false) }
    }

    fun tap(n: Nd): Boolean {
        val r = Rect(n.rect)
        if (r.width() <= 0 || r.height() <= 0) return false
        val x = r.exactCenterX().coerceIn(2f, sw - 2f)
        val y = r.exactCenterY().coerceIn(2f, sh - 2f)
        return tap(x, y)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, dur: Long = 300): Boolean {
        val hide = overPanel(x1, y1) || overPanel(x2, y2)
        if (hide) { panel.setHidden(true); sleep(80) }
        try {
            val path = Path(); path.moveTo(x1, y1); path.lineTo(x2, y2)
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, dur)).build()
            val latch = CountDownLatch(1)
            val ok = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { latch.countDown() }
                override fun onCancelled(d: GestureDescription?) { latch.countDown() }
            }, null)
            if (ok) latch.await(dur / 1000 + 3, TimeUnit.SECONDS)
            return ok
        } finally { if (hide) panel.setHidden(false) }
    }

    /** met le nœud à l'écran (défilement de la page) */
    fun ensureVisible(n: Nd) {
        val top = (sh * 0.10).toInt(); val bot = (sh * 0.93).toInt()
        val r = n.rect
        if (r.top >= top && r.bottom <= bot && r.left >= 0 && r.right <= sw + 2) return
        try {
            n.node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
            sleep(200)
            n.node.refresh()
            n.node.getBoundsInScreen(n.rect)
        } catch (_: Exception) {}
    }

    /** clic dans la page : action « clic » de l'élément (ou de son parent cliquable), sinon appui sur l'écran */
    fun click(n: Nd?, scroll: Boolean = true): Boolean {
        if (n == null) return false
        if (scroll) ensureVisible(n)
        val t = n.clickTarget()
        if (t != null) { try { if (t.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true } catch (_: Exception) {} }
        return tap(n)
    }

    /** clic rapide (rafales) : pas de défilement, pas d'appui sur l'écran si l'élément n'est pas cliquable */
    fun clickFast(n: Nd?): Boolean {
        if (n == null) return false
        val t = n.clickTarget()
        if (t != null) { try { return t.node.performAction(AccessibilityNodeInfo.ACTION_CLICK) } catch (_: Exception) {} }
        return false
    }

    fun back() { performGlobalAction(GLOBAL_ACTION_BACK) }

    /** défile la page d'un écran vers le bas (down) ou le haut */
    fun scrollPage(down: Boolean, s: Snap = snap()): Boolean {
        val sc = s.all.filter { it.scrollable && s.present(it) && it.w > sw / 2 }.maxByOrNull { it.w.toLong() * it.h }
        if (sc != null) {
            val act = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            try { if (sc.node.performAction(act)) { sleep(350); return true } } catch (_: Exception) {}
        }
        val x = sw / 2f
        val ok = if (down) swipe(x, sh * 0.72f, x, sh * 0.30f, 280) else swipe(x, sh * 0.30f, x, sh * 0.72f, 280)
        sleep(300)
        return ok
    }

    /** Ouvre une adresse dans le navigateur (onglet réutilisé : pas d'accumulation d'onglets) */
    fun openUrl(url: String) {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        i.putExtra("com.android.browser.application_id", packageName)
        i.setPackage(browserPkg)
        try { startActivity(i) } catch (_: Exception) {
            i.setPackage(null)
            try { startActivity(i) } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------- capture d'écran
    /** Capture l'écran (la fenêtre du bot est masquée pendant la prise). Plusieurs essais (intervalle minimal entre 2 captures). */
    fun takeShot(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) return null
        panel.setHidden(true)
        try {
            sleep(220)
            for (attempt in 0 until 4) {
                var bmp: Bitmap? = null
                val latch = CountDownLatch(1)
                try {
                    takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                        override fun onSuccess(r: ScreenshotResult) {
                            try {
                                val hb = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                                bmp = hb?.copy(Bitmap.Config.ARGB_8888, false)
                                r.hardwareBuffer.close()
                            } catch (_: Exception) {}
                            latch.countDown()
                        }
                        override fun onFailure(code: Int) { latch.countDown() }
                    })
                    latch.await(6, TimeUnit.SECONDS)
                } catch (_: Exception) {}
                val b = bmp
                if (b != null) return b
                sleep(450L + attempt * 300L)
            }
            return null
        } finally { panel.setHidden(false) }
    }
}
