package com.taskbot.pr

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Service d'accessibilité : lit l'écran du navigateur (pr.social + réseaux sociaux), clique, fait les captures
 * d'écran et affiche la petite fenêtre du bot par-dessus Chrome.
 */
class BotService : AccessibilityService() {
    companion object {
        @Volatile var instance: BotService? = null
        private val BROWSERS = listOf("com.android.chrome", "com.microsoft.emmx", "org.mozilla.firefox", "com.brave.browser",
            "com.sec.android.app.sbrowser", "com.opera.browser", "com.kiwibrowser.browser")
        private val TITLE = Regex("(abonnement|commentaires?|j'?aime|like)[a-z ]{0,30}(?: sur | on | · |·)(instagram|tiktok|tik tok|youtube|snapchat)")
        private val PRICE = Regex("[$]\\s*(\\d+[.,]\\d+)")
        private val SOCIAL_HOST = mapOf("instagram" to "instagram.com", "tiktok" to "tiktok.com", "youtube" to "youtu", "snapchat" to "snapchat.com")
    }

    private val ui = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var panel: LinearLayout? = null
    private var statusView: TextView? = null
    private var toggleBtn: Button? = null
    private var panelShown = false

    @Volatile private var running = false
    private var worker: Thread? = null

    data class Card(val node: AccessibilityNodeInfo, val plat: String, val kind: String, val price: Double)

    // ---------------------------------------------------------------- cycle de vie
    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        buildPanel()
        ui.post(watcher)
        if (Prefs.wantRun(this)) startBot()        // redémarrage automatique si le bot était en marche
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        stopBot(false)
        ui.removeCallbacks(watcher)
        hidePanel()
        instance = null
        super.onDestroy()
    }

    /** Affiche la fenêtre du bot dès qu'un navigateur est au premier plan (ou pendant que le bot tourne) */
    private val watcher = object : Runnable {
        override fun run() {
            val pkg = rootInActiveWindow?.packageName?.toString() ?: ""
            if (running || pkg in BROWSERS) showPanel() else if (pkg.isNotEmpty() && pkg != packageName) hidePanel()
            ui.postDelayed(this, 1000)
        }
    }

    // ---------------------------------------------------------------- fenêtre flottante
    private fun buildPanel() {
        val p = LinearLayout(this)
        p.orientation = LinearLayout.VERTICAL
        p.setBackgroundColor(Color.argb(225, 20, 20, 24))
        p.setPadding(18, 12, 18, 12)
        val head = TextView(this)
        head.text = "🤖 Task Bot  (glisser pour déplacer)"
        head.setTextColor(Color.WHITE)
        head.textSize = 12f
        val st = TextView(this)
        st.setTextColor(Color.rgb(255, 190, 60))
        st.textSize = 12f
        st.text = Prefs.lastStatus(this)
        st.maxWidth = (resources.displayMetrics.widthPixels * 0.75).toInt()
        val b = Button(this)
        b.textSize = 13f
        b.setOnClickListener { if (running) stopBot(true) else startBot() }
        p.addView(head); p.addView(st); p.addView(b)
        panel = p; statusView = st; toggleBtn = b
        updateToggle()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = 20; lp.y = 300
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0
        head.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y }
                MotionEvent.ACTION_MOVE -> { lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt(); try { wm?.updateViewLayout(p, lp) } catch (_: Exception) {} }
            }
            true
        }
        p.tag = lp
    }

    private fun showPanel() {
        val p = panel ?: return
        if (panelShown) return
        try { wm?.addView(p, p.tag as WindowManager.LayoutParams); panelShown = true } catch (_: Exception) {}
    }

    private fun hidePanel() {
        val p = panel ?: return
        if (!panelShown) return
        try { wm?.removeView(p) } catch (_: Exception) {}
        panelShown = false
    }

    private fun updateToggle() { toggleBtn?.text = if (running) "■ Stop" else "▶ Démarrer" }

    private fun status(s: String) {
        Prefs.setLastStatus(this, s)
        ui.post { statusView?.text = s }
    }

    // ---------------------------------------------------------------- démarrage / arrêt
    fun startBot() {
        if (running) return
        running = true
        Prefs.setWantRun(this, true)
        if (Prefs.startedAt(this) == 0L) Prefs.setStartedAt(this, System.currentTimeMillis())
        ui.post { updateToggle() }
        val t = Thread { loop() }
        t.isDaemon = true
        worker = t
        t.start()
    }

    fun stopBot(byUser: Boolean) {
        running = false
        if (byUser) { Prefs.setWantRun(this, false); Prefs.setStartedAt(this, 0L) }
        status("arrêté")
        ui.post { updateToggle() }
    }

    // ---------------------------------------------------------------- outils d'écran
    private fun root(): AccessibilityNodeInfo? = rootInActiveWindow
    private fun pkgOf(r: AccessibilityNodeInfo?) = r?.packageName?.toString() ?: ""
    private fun sleep(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) {} }

    private fun <T> waitFor(ms: Long, f: () -> T?): T? {
        val t0 = System.currentTimeMillis()
        while (running && System.currentTimeMillis() - t0 < ms) {
            val r = try { f() } catch (_: Exception) { null }
            if (r != null) return r
            sleep(250)
        }
        return null
    }

    /** Adresse de la page (barre d'adresse du navigateur) */
    private fun url(r: AccessibilityNodeInfo?): String {
        val n = Ax.first(r) { (it.viewIdResourceName ?: "").endsWith(":id/url_bar") }
        return Ax.norm(n?.text?.toString())
    }

    private fun tap(n: AccessibilityNodeInfo): Boolean {
        val r = Rect(); n.getBoundsInScreen(r)
        if (r.width() <= 0 || r.height() <= 0) return false
        val path = Path(); path.moveTo(r.exactCenterX(), r.exactCenterY())
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        val latch = CountDownLatch(1)
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { latch.countDown() }
            override fun onCancelled(d: GestureDescription?) { latch.countDown() }
        }, null)
        if (ok) latch.await(2, TimeUnit.SECONDS)
        return ok
    }

    /** Clique un élément : action « clic » de l'élément ou de son parent, sinon appui sur l'écran */
    private fun click(n: AccessibilityNodeInfo): Boolean {
        val c = Ax.clickableAncestor(n)
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        return tap(n)
    }

    private fun findLabel(r: AccessibilityNodeInfo?, re: Regex): AccessibilityNodeInfo? = Ax.first(r) { re.containsMatchIn(Ax.label(it)) }
    private fun findExact(r: AccessibilityNodeInfo?, vararg words: String): AccessibilityNodeInfo? =
        Ax.first(r) { val l = Ax.label(it); words.any { w -> l == w } }

    /** Bouton « Commencer · $0.0024 » (le libellé contient aussi le prix) */
    private fun findStart(r: AccessibilityNodeInfo?): AccessibilityNodeInfo? =
        Ax.first(r) { val l = Ax.label(it); l.startsWith("commencer") && l.length < 40 && Ax.clickableAncestor(it) != null }

    /** Déduit réseau + type de tâche d'un texte de panneau */
    private fun detect(t0: String): Pair<String, String>? {
        val t = t0.lowercase()
        val plat = when {
            t.contains("tiktok") || t.contains("tik tok") -> "tiktok"
            t.contains("instagram") -> "instagram"
            t.contains("youtube") -> "youtube"
            t.contains("snapchat") -> "snapchat"
            else -> return null
        }
        val kind = when {
            Regex("(commentaire|comment)").containsMatchIn(t) -> "comment"
            Regex("(suivez|suivre|abonn|follow|subscribe)").containsMatchIn(t) -> "subscribe"
            Regex("(j'aime|aimez|like)").containsMatchIn(t) -> "like"
            else -> "subscribe"
        }
        return Pair(plat, kind)
    }

    private fun back() { performGlobalAction(GLOBAL_ACTION_BACK) }

    // ---------------------------------------------------------------- capture d'écran → galerie
    private fun screenshot(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        var bmp: Bitmap? = null
        val latch = CountDownLatch(1)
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
        val b = bmp ?: return false
        return try {
            val v = ContentValues()
            v.put(MediaStore.Images.Media.DISPLAY_NAME, "taskbot_" + System.currentTimeMillis() + ".png")
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/TaskBot")
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
            if (uri == null) false else {
                contentResolver.openOutputStream(uri)?.use { out -> b.compress(Bitmap.CompressFormat.PNG, 100, out) }
                true
            }
        } catch (_: Exception) { false }
    }

    // ---------------------------------------------------------------- recherche de tâche
    private fun parseCards(r: AccessibilityNodeInfo?): List<Card> {
        val out = ArrayList<Card>()
        Ax.walk(r, 0) { n ->
            if (n.isClickable && n.isVisibleToUser) {
                val t = Ax.subtreeText(n)
                if (t.length < 500) {
                    val ms = TITLE.findAll(t).toList()
                    val pm = PRICE.find(t)
                    if (ms.size == 1 && pm != null) {
                        val m = ms[0]
                        val k = m.groupValues[1]
                        val kind = if (k.startsWith("abonn")) "subscribe" else if (k.startsWith("comment")) "comment" else "like"
                        val plat = m.groupValues[2].replace("tik tok", "tiktok")
                        val price = pm.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0
                        out.add(Card(n, plat, kind, price))
                    }
                }
            }
        }
        return out
    }

    private fun paused(p: String): Boolean = Prefs.pauseUntil(this, p) > System.currentTimeMillis()

    private fun allowed(c: Card): Boolean {
        if (!NETS.contains(c.plat)) return false
        if (!Prefs.enabled(this, c.plat)) return false
        if (paused(c.plat)) return false
        if (c.plat == "tiktok" && c.kind == "like") return false      // jamais de J'aime TikTok
        return true
    }

    /** Fin de pause : le quota du réseau est rechargé */
    private fun refreshPauses() {
        for (p in NETS) {
            val u = Prefs.pauseUntil(this, p)
            if (u > 0 && u <= System.currentTimeMillis() + 5000) { Prefs.setLot(this, p, 0); if (u <= System.currentTimeMillis()) Prefs.setPauseUntil(this, p, 0L) }
        }
    }

    private fun finishedTask(p: String) {
        Prefs.addTotal(this, p)
        val lot = Prefs.lot(this, p) + 1
        Prefs.setLot(this, p, lot)
        val lim = Prefs.limit(this, p)
        if (lim > 0 && lot >= lim) {
            Prefs.setPauseUntil(this, p, System.currentTimeMillis() + Prefs.pause(this, p) * 60000L)
            status(NET_LABEL[p] + " : limite " + lim + " atteinte → pause " + Prefs.pause(this, p) + " min")
        }
    }

    // ---------------------------------------------------------------- boucle principale
    private fun loop() {
        while (running) {
            try {
                val dur = Prefs.durMin(this) * 60000L
                val st = Prefs.startedAt(this)
                if (st > 0 && System.currentTimeMillis() - st >= dur) { Prefs.setWantRun(this, false); Prefs.setStartedAt(this, 0L); status("durée atteinte"); running = false; ui.post { updateToggle() }; break }
                refreshPauses()
                cycle()
            } catch (e: Exception) {
                status("incident : " + (e.message ?: e.javaClass.simpleName) + " → reprise")
                sleep(1500)
            }
        }
    }

    private fun cycle() {
        val r = root()
        val pkg = pkgOf(r)
        if (r == null || pkg !in BROWSERS) { status("ouvrez pr.social dans Chrome"); sleep(1500); return }
        val u = url(r)
        if (u.isNotEmpty() && !u.contains("pr.social")) {
            if (SOCIAL_HOST.values.any { u.contains(it) }) { back(); sleep(900); return }
            status("allez sur pr.social/tasks"); sleep(1500); return
        }

        // tâche suivante / en cours déjà affichée
        findLabel(r, Regex("^(tache suivante|afficher d'autres taches)"))?.let { click(it); sleep(500); return }

        // tâche en cours déjà commencée : on la continue d'abord
        if (findStart(r) == null) {
            val cont = findExact(r, "continuer")
            if (cont != null && Ax.subtreeText(r).lowercase().contains("tache en cours")) {
                status("tâche en cours → Continuer")
                click(cont); sleep(1200)
                val rr = root()
                val d = detect(Ax.subtreeText(rr ?: return))
                if (d != null && !(d.first == "tiktok" && d.second == "like")) doTask(d.first, d.second) else { cancelTask() }
                return
            }
        }
        // détail d'une tâche déjà ouvert : bouton « Commencer »
        val start = findStart(r)
        var cardPlat = ""; var cardKind = ""
        if (start == null) {
            val cards = parseCards(r).filter { allowed(it) }.sortedByDescending { it.price }
            if (cards.isEmpty()) {
                status("recherche de tâche…")
                sweepTabs(r)
                return
            }
            val c = cards[0]
            status("tâche " + c.plat + " " + c.kind + " $" + c.price)
            for (i in 0 until 3) { click(c.node); sleep(60) }
            cardPlat = c.plat; cardKind = c.kind
            if (waitFor(4000) { findStart(root()) } == null) return
        }
        val r2 = root()
        val panelText = Ax.subtreeText(r2 ?: return)
        val m = TITLE.find(panelText)
        var plat = m?.groupValues?.get(2)?.replace("tik tok", "tiktok") ?: cardPlat
        val k = m?.groupValues?.get(1) ?: cardKind
        var kind = if (k.startsWith("abonn") || k == "subscribe") "subscribe" else if (k.startsWith("comment") || k == "comment") "comment" else if (k.isNotEmpty()) "like" else ""
        if (plat.isEmpty() || kind.isEmpty()) { detect(panelText)?.let { if (plat.isEmpty()) plat = it.first; if (kind.isEmpty()) kind = it.second } }
        if (plat.isEmpty() || !NETS.contains(plat)) { status("réseau non reconnu"); cancelTask(); return }
        if (plat == "tiktok" && kind == "like") { status("J'aime TikTok ignoré"); cancelTask(); return }
        doTask(plat, kind)
    }

    private var tabIdx = 0
    private fun sweepTabs(r: AccessibilityNodeInfo?) {
        // onglets de réseaux : « Instagram 18 », « TikTok 4 », … ; on les parcourt en alternance avec « Tous les réseaux »
        val names = NETS.filter { Prefs.enabled(this, it) && !paused(it) }
        val order = ArrayList<String>()
        order.add("tous les reseaux")
        order.addAll(names.map { NET_LABEL[it]!!.lowercase() })
        tabIdx = (tabIdx + 1) % order.size
        val want = order[tabIdx]
        val tab = Ax.first(r) { val l = Ax.label(it); l.startsWith(want) && l.length < want.length + 8 && Ax.clickableAncestor(it) != null }
        if (tab != null) click(tab)
        sleep(700)
    }

    // ---------------------------------------------------------------- une tâche complète
    private fun doTask(plat: String, kind: String) {
        status(NET_LABEL[plat] + " : démarrage")
        for (i in 0 until 3) { findStart(root())?.let { click(it) }; sleep(120) }
        sleep(600)

        if (kind == "comment") {
            val cp = findLabel(root(), Regex("^(copier|copy|copier le texte)$|copier le commentaire"))
            if (cp != null) { click(cp); sleep(400) }
        }

        val host = SOCIAL_HOST[plat]!!
        val link = waitFor(10000) {
            findLabel(root(), Regex(Regex.escape(host))) ?:
            findLabel(root(), Regex("^(ouvrir|open|aller|acceder)( le| au)? ?(lien|profil|link|profile|video|publication|post)?")) ?:
            findLabel(root(), Regex("(ouvrir|open) (le )?(lien|profil|link|profile)"))
        }
        if (link == null) { status("lien introuvable → annulation"); cancelTask(); return }
        click(link)

        // page du réseau social
        val opened = waitFor(15000) { if (url(root()).contains(host)) true else null }
        if (opened == null) { status("le lien ne s'ouvre pas → annulation"); back(); sleep(600); cancelTask(); return }
        sleep(3000)
        val err = socialAction(plat, kind)
        if (err != null) { status(err + " → annulation"); closeSocial(); cancelTask(); return }
        sleep(900)
        if (!screenshot()) { status("capture d'écran impossible (Android 11+ requis)"); closeSocial(); return }
        status("capture faite → retour sur pr.social")
        closeSocial()

        // preuve : ajout de la capture si la zone existe
        val dz = waitFor(6000) { findLabel(root(), Regex("(collez|coller|ajouter une capture|ajouter une photo|ajouter une image|choisir (un )?fichier|importer|capture d'ecran|parcourir|televerser|upload)")) }
        if (dz != null) uploadPhoto(dz)

        val vb = waitFor(8000) { findLabel(root(), Regex("^(verifier|envoyer la verification|envoyer pour verification|valider|envoyer)")) }
        if (vb == null) { status("bouton Vérifier introuvable"); return }
        click(vb)
        sleep(1200)
        val next = waitFor(8000) { findLabel(root(), Regex("^(tache suivante|afficher d'autres taches)")) }
        if (next != null) { click(next); sleep(400) }
        finishedTask(plat)
        status("tâche envoyée ✔ (" + NET_LABEL[plat] + ")")
    }

    private fun closeSocial() {
        for (i in 0 until 5) {
            val u = url(root())
            if (u.contains("pr.social") || u.isEmpty()) break
            back(); sleep(1000)
        }
    }

    private fun cancelTask() {
        val a = findLabel(root(), Regex("annuler la tache")) ?: return
        click(a); sleep(700)
        val y = waitFor(3000) { findLabel(root(), Regex("^(oui, annuler|oui annuler|oui)")) }
        if (y != null) click(y)
        sleep(800)
    }

    // ---------------------------------------------------------------- actions sur les réseaux
    private fun socialAction(plat: String, kind: String): String? {
        val r0 = root()
        when (plat) {
            "instagram" -> when (kind) {
                "subscribe" -> {
                    val b = waitFor(12000) { findExact(root(), "suivre", "follow", "s'abonner") }
                    if (b != null) { click(b); sleep(1500) }
                    else if (findLabel(root(), Regex("^(abonne|following|demande envoyee|requested)")) == null) return "bouton Suivre introuvable"
                }
                "like" -> {
                    val b = waitFor(14000) { findExact(root(), "j'aime", "like") }
                    if (b == null) {
                        if (findLabel(root(), Regex("^(je n'aime plus|unlike)")) == null) return "bouton J'aime introuvable"
                    } else { click(b); sleep(1200) }
                }
                "comment" -> {
                    val b = waitFor(14000) { findExact(root(), "commenter", "comment") }
                    if (b == null) return "bouton Commenter introuvable"
                    click(b); sleep(1500)
                }
            }
            "tiktok" -> when (kind) {
                "comment" -> {
                    val open = findLabel(root(), Regex("(ajouter un commentaire|add comment)"))
                    if (open == null) {
                        val b = waitFor(12000) { findLabel(root(), Regex("(lire ou ajouter des commentaires|read or add comments|commentaires?$)")) }
                        if (b != null) { click(b); sleep(1500) }
                    }
                }
                else -> sleep(2500)      // abonnement TikTok : on ne clique PAS sur « Suivre », on capture seulement
            }
            "youtube" -> when (kind) {
                "subscribe" -> {
                    val b = waitFor(20000) { findExact(root(), "s'abonner", "subscribe") }
                    if (b != null) { click(b); sleep(1500) }
                    else if (findLabel(root(), Regex("^(abonne|subscribed)")) == null) return "bouton S'abonner introuvable"
                }
                "like" -> {
                    val b = waitFor(20000) { findLabel(root(), Regex("^(aimer cette video|like this video|j'aime)")) }
                    if (b == null) return "bouton J'aime introuvable"
                    click(b); sleep(1200)
                }
                "comment" -> {
                    val b = waitFor(20000) { findLabel(root(), Regex("(commentaires|comments)")) }
                    if (b != null) { click(b); sleep(1500) }
                }
            }
            else -> sleep(2500)
        }
        @Suppress("UNUSED_VARIABLE") val unused = r0
        return null
    }

    // ---------------------------------------------------------------- dépôt de la capture (sélecteur de photos Android)
    private fun uploadPhoto(zone: AccessibilityNodeInfo) {
        status("dépôt de la capture…")
        click(zone)
        // le sélecteur de fichiers / photos s'ouvre : on attend qu'une autre application soit au premier plan
        val picker = waitFor(8000) { val p = pkgOf(root()); if (p.isNotEmpty() && p !in BROWSERS) p else null }
        if (picker == null) { status("sélecteur de photos non ouvert"); return }
        sleep(1200)
        val photo = waitFor(8000) {
            Ax.first(root()) { n ->
                val l = Ax.label(n)
                (n.isClickable) && (l.startsWith("photo") || l.contains("screenshot") || l.contains("capture") || l.contains("taskbot") || l.startsWith("image"))
            }
        }
        if (photo != null) { click(photo); sleep(800) }
        val ok = Ax.first(root()) { val l = Ax.label(it); n(l) }
        if (ok != null) { click(ok); sleep(800) }
        waitFor(8000) { if (pkgOf(root()) in BROWSERS) true else null }
        sleep(1500)
    }

    private fun n(l: String) = l == "selectionner" || l == "select" || l == "terminer" || l == "done" || l == "ajouter" || l == "ok" || l == "choisir"
}
