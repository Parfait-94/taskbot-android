package com.taskbot.pr

import android.content.Context
import java.util.Locale

class JobFail(msg: String) : Exception(msg)

class Job(val id: String, val platform: String, var kind: String, val price: Double, val handle: String?) {
    var stage = 0
    var link: String? = null
    var viaMy = false
    var proofSent = false
    var resumed = false
}

class Task(val nd: Nd, val id: String, val platform: String, val price: Double, val kind: String, val handle: String?, val places: Int, val limited: Boolean) {
    var scarce = false
}

class TabInfo(val key: String, val name: String, val count: Int, val nd: Nd, val locked: Boolean)
class BannerTask(val btn: Nd?, val text: String, val platform: String, val kind: String)
class Link(val nd: Nd, val url: String?, val how: String)

/**
 * Logique du bot : portage de platform.js (extension Edge v2.8.20) pour Android.
 * Tourne dans un fil de travail ; lit l'écran par instantanés ([Snap]) et agit par clics d'accessibilité.
 */
class Engine(val b: BotService, private val myGen: Int) {
    private val ctx: Context get() = b
    val running: Boolean get() = b.isRunning && b.gen == myGen
    val proof = Proof(b, this)
    private val social = Social(b, this)

    // ---------------------------------------------------------------- outils
    fun now() = System.currentTimeMillis()
    fun status(s: String) = b.status(s)
    fun sleep(ms: Long) = b.sleep(ms)
    fun fail(m: String): Nothing = throw JobFail(m)
    fun failProof(m: String): Nothing = throw JobFail("PROOF:$m")
    private fun fmtTime(sec: Long) = String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60)
    fun lab(p: String?) = Cfg.TAB_LABEL[p ?: ""] ?: (p ?: "")

    /** attend qu'une condition (lue sur un instantané frais) soit vraie */
    fun <T> until(ms: Long, step: Long = 100, f: (Snap) -> T?): T? {
        val t0 = now()
        do {
            if (!running) return null
            val s = b.snap()
            val r = try { f(s) } catch (e: JobFail) { throw e } catch (_: Exception) { null }
            if (r != null) return r
            if (now() - t0 >= ms) break
            sleep(step)
        } while (true)
        return null
    }

    // ---------------------------------------------------------------- états de la page
    fun placesTaken(s: Snap) = Cfg.PLACES_TAKEN_RE.containsMatchIn(s.text)
    fun verifPending(s: Snap) = Cfg.VERIF_PENDING_RE.containsMatchIn(s.text)
    fun activePanel(s: Snap) = Cfg.ACTIVE_PANEL_RE.containsMatchIn(s.text)

    private var pageHint = "tasks"
    fun onMyTasksPage(s: Snap): Boolean {
        if (s.url.isNotEmpty()) return Regex("my-tasks|mes-taches|mes_taches|/my\\b").containsMatchIn(s.url)
        return pageHint == "my"
    }
    fun onPrPage(s: Snap): Boolean {
        if (s.url.isNotEmpty()) return s.url.contains("pr.social")
        return Regex("(mes taches|tous les reseaux|associez un compte|taches premium)").containsMatchIn(s.text)
    }
    fun isSocialPage(s: Snap, plat: String?): Boolean {
        if (s.pkg !in BotService.BROWSERS) return false
        if (s.url.isNotEmpty()) {
            if (plat == null) return Cfg.HOST_URL.values.any { it.containsMatchIn(s.url) }
            return Cfg.HOST_URL[plat]!!.containsMatchIn(s.url)
        }
        return !onPrPage(s)       // barre d'adresse masquée : si ce n'est pas pr.social, c'est le réseau
    }

    // ---------------------------------------------------------------- boutons par texte
    fun findBtn(s: Snap, words: List<String>): Nd? {
        val cands = s.all.filter { s.present(it) && it.label.isNotEmpty() && it.label.length < 200 && it.enabled && (it.clickable || it.cls.contains("Button")) }
        cands.firstOrNull { c -> words.any { w -> c.exact(w) } }?.let { return it }
        cands.firstOrNull { c -> c.label.length < 120 && words.any { c.label.contains(it) } }?.let { return it }
        return s.all.firstOrNull { n -> s.present(n) && n.enabled && n.label.length in 4..79 && words.any { n.label.contains(it) } }
    }
    fun findStart(s: Snap) = findBtn(s, Cfg.START)
    fun findNext(s: Snap) = findBtn(s, Cfg.NEXT)

    fun findVerifyBtn(s: Snap): Nd? {
        val nodes = s.all.filter { s.present(it) && it.enabled && it.label.length in 3..79 }
        for (w in Cfg.VERIFY_WORDS) {
            nodes.firstOrNull { it.label == w || (it.label.length < 60 && it.label.contains(w)) }?.let { return it }
        }
        return null
    }

    // ---------------------------------------------------------------- écrans bloqués (places prises / vérification en cours)
    fun clickNextTask(reason: String): Boolean {
        val btn = findNext(b.snap()) ?: return false
        status("$reason → suivante")
        b.click(btn)
        sleep(350)
        return true
    }

    fun waitForVerification() {
        val end = now() + Cfg.VERIF_WAIT_MS
        val start = now()
        while (running && now() < end) {
            val s = b.snap()
            status("vérif. en cours – attente " + fmtTime(((end - now()) / 1000).coerceAtLeast(0)))
            if (!verifPending(s)) { status("vérif. terminée – reprise"); sleep(500); return }
            if (now() - start > 45000 && findNext(s) != null) { status("vérif. en cours – autres tâches…"); clickNextTask("vérif. → autres tâches"); return }
            sleep(1000)
        }
        if (findNext(b.snap()) != null) clickNextTask("fin attente vérif.")
    }

    fun recoverFromBlockedScreen(): Boolean {
        val s = b.snap()
        if (placesTaken(s)) return clickNextTask("places prises")
        if (verifPending(s)) { waitForVerification(); return true }
        if (findNext(s) != null) return clickNextTask("écran suivant")
        return false
    }

    // ---------------------------------------------------------------- détection des tâches
    private val kwRe = Cfg.KEYWORDS
    fun platInText(t: String): String? {
        var best: String? = null; var bi = Int.MAX_VALUE
        for ((p, kws) in kwRe) for (k in kws) { val i = t.indexOf(k); if (i in 0 until bi) { best = p; bi = i } }
        return best
    }
    private val kComment = Regex("(commentaire|commenter|comment\\b|laisse.*commentaire|laisser un commentaire)")
    private val kSub = Regex("(abonn|subscri)")
    private val kLike = Regex("(j.?aime|\\blikes?\\b)")
    private val kLikeNo = Regex("(abonn|subscri|commentaire|comment)")
    fun detectKind(t: String): String {
        if (kComment.containsMatchIn(t) && !kSub.containsMatchIn(t)) return "comment"
        if (kLike.containsMatchIn(t) && !kLikeNo.containsMatchIn(t)) return "like"
        if (kSub.containsMatchIn(t)) return "subscribe"
        return "auto"
    }
    private val priceRe = Regex("[$]\\s*\\d")
    private val priceVal = Regex("[$](\\d+(?:[.,]\\d+)?)")
    private val placesRe = Regex("places?\\s*[:：]?\\s*(\\d[\\d.,\u202f\u00a0]*)")
    private val handleRe = Regex("@([A-Za-z0-9._]{1,40}?)(?=\\s*[·•|\\-–]|\\s|places?\\b|$)")
    private val digitsRe = Regex("[\\d.,$]+")
    private val kindWord = Regex("(abonn|subscri|suivre|follow|commentaire|comment|j.?aime|\\blike)")

    private fun readPrice(sub: String): Double {
        val m = priceVal.find(sub.replace(" ", "")) ?: return 0.0
        return m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0
    }
    private fun readPlaces(sub: String): Int {
        val m = placesRe.find(sub) ?: return Int.MAX_VALUE
        return m.groupValues[1].replace(Regex("[^\\d]"), "").toIntOrNull() ?: Int.MAX_VALUE
    }
    private fun hashId(sub: String): String {
        var h = 0
        val t = sub.replace(digitsRe, "").take(200)
        for (c in t) h = h * 31 + c.code
        return "t" + Integer.toUnsignedString(h, 36)
    }

    /** toutes les cartes de tâche visibles (ancrées sur le prix « $ ») : feuille = la plus petite carte contenant le titre */
    fun collect(s: Snap): List<Task> {
        val tabKey = if (curTab != null && curTab != "all") curTab else null
        val out = ArrayList<Task>(); val seenNd = HashSet<Nd>(); val seenId = HashSet<String>()
        for (pn in s.all) {
            if (!s.present(pn) || pn.label.isEmpty() || pn.label.length > 400 || !priceRe.containsMatchIn(pn.label)) continue
            var card: Nd? = null
            var c: Nd? = pn
            var steps = 0
            while (c != null && steps < 7) {
                val sub = c.sub ?: break
                if (priceRe.findAll(sub).count() > 1) break
                if (sub.length > 400) break
                if (sub.length >= 8 && (platInText(sub) != null || kindWord.containsMatchIn(sub))) { card = c; break }
                c = c.parent; steps++
            }
            if (card == null) {
                val ps = pn.sub ?: continue
                if (tabKey == null || ps.length < 5) continue
                card = pn
            }
            if (!seenNd.add(card)) continue
            val sub = card.sub ?: continue
            if (sub.length < 8 || sub.length > 400) continue
            if (card.h < 24 || card.h >= s.sh * 0.6 || card.w < 60) continue
            if (Cfg.NOT_TASK_RE.containsMatchIn(sub)) continue
            val platform = platInText(sub) ?: tabKey ?: (if (knownTabs) null else "instagram") ?: continue
            val id = hashId(sub)
            if (!seenId.add(id)) continue
            val hm = handleRe.find(card.raw.ifEmpty { sub })
            out.add(Task(card, id, platform, readPrice(sub), detectKind(sub), hm?.let { "@" + it.groupValues[1].trimEnd('.') },
                readPlaces(sub), limitInfo(sub, false) != null))
        }
        return out
    }

    // ---------------------------------------------------------------- anti-doublon
    private val attempted = HashMap<String, Long>()
    private fun isAttempted(id: String): Boolean { val t = attempted[id] ?: return false; if (now() - t > Cfg.ATTEMPT_TTL) { attempted.remove(id); return false }; return true }
    fun markAttempted(id: String) { attempted[id] = now() }
    fun unmarkAttempted(id: String) { attempted.remove(id) }
    fun normUrl(u: String): String {
        return try { val x = java.net.URI(if (u.startsWith("http")) u else "https://$u"); ((x.host ?: "") + (x.path ?: "")).trimEnd('/').lowercase() } catch (_: Exception) { u.lowercase() }
    }

    // ---------------------------------------------------------------- onglets « Réseaux »
    private var curTab: String? = null
    private var knownTabs = false
    private val tabsTried = HashSet<String>()
    private var turnOnly: String? = null
    private var lastDonePlat: String? = null
    private var lastTourEnd: String? = null
    private var picked: Nd? = null
    private var pickedId: String? = null
    private var bestAllPrice = 0.0
    private var bestAllTs = 0L
    private val lockIconRe = Regex("(^|[\\s_-])(lock|locked|cadenas|verrouille)")

    fun networkTabs(s: Snap): List<TabInfo> {
        val lockNd = s.leafBySub(Cfg.LOCK_RE, 90).firstOrNull()
        val lockTop = lockNd?.rect?.top ?: Int.MAX_VALUE
        val out = ArrayList<TabInfo>(); val seen = HashSet<String>()
        for (e in s.leafBySub(Cfg.TAB_RE, 90)) {
            val m = Cfg.TAB_RE.find(e.sub ?: continue) ?: continue
            if (m.groupValues[3].isNotEmpty() && parseWait(m.groupValues[3]) == null) continue   // suffixe sans chronomètre = en-tête de liste
            val key = Cfg.TAB_NAMES[m.groupValues[1]] ?: continue
            if (!seen.add(key)) continue
            val ct = e.clickTarget()
            val iconLock = (ct ?: e).descendants().any { lockIconRe.containsMatchIn(it.ld) || lockIconRe.containsMatchIn(it.vid.lowercase()) }
            val locked = e.rect.top >= lockTop - 1 || iconLock || (ct != null && !ct.enabled)
            out.add(TabInfo(key, m.groupValues[1], m.groupValues[2].toIntOrNull() ?: 0, e, locked))
        }
        return out.sortedWith(compareBy({ it.nd.rect.top / 12 }, { it.nd.rect.left }))
    }

    fun activeTabKey(s: Snap): String? {
        val h = s.leafBySub(Cfg.HEAD_RE, 120).firstOrNull()
        val m = h?.sub?.let { Cfg.HEAD_RE.find(it) }
        if (m != null) return Cfg.TAB_NAMES[m.groupValues[1]]
        return curTab
    }

    private fun isNetOn(p: String) = Prefs.enabled(ctx, p)
    private fun anyOn(): Boolean {
        val any = NETS.any { isNetOn(it) && !isLimited(it) }
        val limitedOn = NETS.any { isLimited(it) && (isNetOn(it) || Prefs.autoOff(ctx, it)) }
        return any && !limitedOn        // un réseau en limite → « Tous les réseaux » désactivé
    }
    fun usableTabs(s: Snap): List<TabInfo> {
        val ao = anyOn()
        fun rank(t: TabInfo) = if (t.key == "all") -1 else (Cfg.PRIORITY.indexOf(t.key).let { if (it < 0) 99 else it })
        return networkTabs(s).filter { !it.locked && (if (it.key == "all") ao else (isNetOn(it.key) && !isLimited(it.key))) }.sortedBy { rank(it) }
    }

    /** réseaux cochés, non limités, dont l'onglet n'est pas verrouillé */
    fun freePlatforms(s: Snap): List<String> {
        val tabs = networkTabs(s)
        return NETS.filter { p ->
            if (!isNetOn(p) || isLimited(p)) return@filter false
            val t = tabs.firstOrNull { it.key == p }
            !(t != null && t.locked)
        }
    }

    fun clickTabFast(tab: TabInfo) {
        for (i in 0 until 3) {
            if (!running) return
            var t = tab
            val alive = try { t.nd.node.refresh() } catch (_: Exception) { false }
            if (!alive) t = networkTabs(b.snap()).firstOrNull { it.key == tab.key } ?: tab
            b.click(t.nd)
            curTab = tab.key
            val ok = until(750, 60) { s ->
                val h = s.leafBySub(Cfg.HEAD_RE, 120).firstOrNull()
                val m = h?.sub?.let { Cfg.HEAD_RE.find(it) }
                if (m != null && Cfg.TAB_NAMES[m.groupValues[1]] == tab.key) true else null
            }
            if (ok == true) break
        }
    }

    // ---------------------------------------------------------------- choix de la tâche (meilleur prix, tâche rare d'abord)
    private fun pickNow(s: Snap): Task? {
        val all = collect(s)
        val list = all.filter { t ->
            isNetOn(t.platform) && !isAttempted(t.id) && !t.limited && !isLimited(t.platform)
                && (turnOnly == null || t.platform == turnOnly)
                && !(t.platform == "tiktok" && t.kind == "like")
        }
        val onAll = curTab == null || curTab == "all"
        fun kindRank(t: Task) = if (t.kind == "comment") 0 else if (t.kind == "like") 2 else 1
        val scarceN = Cfg.SCARCE
        fun isScarce(t: Task) = scarceN > 0 && t.places <= scarceN && t.kind != "like"
        val sorted = list.withIndex().sortedWith(Comparator { x, y ->
            val a = x.value; val c = y.value
            val sc = (if (isScarce(c)) 1 else 0) - (if (isScarce(a)) 1 else 0)
            if (sc != 0) return@Comparator sc
            if (Math.abs(c.price - a.price) > 1e-7) return@Comparator if (c.price > a.price) 1 else -1
            val kr = kindRank(a) - kindRank(c)
            if (kr != 0) return@Comparator kr
            x.index - y.index
        }).map { it.value }
        val p = sorted.firstOrNull()
        if (onAll) { bestAllPrice = p?.price ?: 0.0; bestAllTs = now() }
        if (p == null) return null
        p.scarce = isScarce(p)
        if (!p.scarce && turnOnly == null && !onAll && bestAllPrice - p.price > 1e-7 && now() - bestAllTs < 9000) return null
        return p
    }

    private fun pollFor(ms: Long): Task? {
        val t0 = now()
        do {
            if (!running) return null
            val s = b.snap()
            updateHud(s)
            var p = pickNow(s)
            if (p != null && p.scarce) { status("⚡ tâche rare (" + p.places + " place) → clic immédiat"); return p }
            if (p != null) {
                // une tâche est apparue : on laisse la liste se compléter un instant, puis on clique la MIEUX PAYÉE
                sleep(Cfg.SETTLE_MS)
                p = pickNow(b.snap())
                if (p != null) return p
            }
            sleep(Cfg.POLL_MS)
        } while (now() - t0 < ms)
        return null
    }

    private fun seeTask(ms: Long): Task? {
        val t0 = now()
        do {
            if (!running) return null
            val p = pickNow(b.snap())
            if (p != null) return p
            sleep(Cfg.POLL_MS)
        } while (now() - t0 < ms)
        return null
    }

    private fun shuffle(l: List<String>) = l.shuffled()

    /** TOUR ALÉATOIRE : on cherche réseau par réseau dans un ordre tiré au hasard ; le réseau qui vient d'être servi passe en dernier */
    fun sweepForTask(): Task? {
        val s0 = b.snap()
        val tabs = usableTabs(s0)
        knownTabs = tabs.isNotEmpty() || networkTabs(s0).isNotEmpty()
        if (tabs.isEmpty()) return pollFor(Cfg.DWELL_ALL)
        val all = tabs.firstOrNull { it.key == "all" }
        val plats = freePlatforms(s0)
        if (plats.isEmpty()) return null
        var order = shuffle((if (all != null) listOf("all") else emptyList()) + plats)
        val ld = lastDonePlat
        if (ld != null && order.size > 1 && order.contains(ld)) order = order.filter { it != ld } + ld
        if (order.size > 1 && order[0] == lastTourEnd) order = order.drop(1) + order[0]
        for (p in order) {
            if (!running) return null
            if (p != "all" && (isLimited(p) || !isNetOn(p))) continue
            val isAll = p == "all"
            val cur = usableTabs(b.snap())
            val tab = (if (isAll) cur.firstOrNull { it.key == "all" } else cur.firstOrNull { it.key == p }) ?: all ?: continue
            turnOnly = if (isAll) null else p
            try {
                status("tour · recherche " + (if (isAll) "Tous les réseaux" else lab(p)))
                clickTabFast(tab)
                val cnt = (networkTabs(b.snap()).firstOrNull { it.key == tab.key } ?: tab).count
                var pk: Task? = null
                if (isAll) {
                    pk = pollFor(Cfg.DWELL_ALL)
                    if (pk == null && cnt > 0) pk = pollFor(Cfg.LOAD_GRACE)
                } else {
                    // on VOIT la tâche, on passe sur « Tous les réseaux » (aucun clic de tâche), on revient aussitôt sur le réseau
                    // et là seulement on clique vite → liste fraîche, tâche encore là
                    var seen = seeTask(Cfg.DWELL_OTHER)
                    if (seen == null && cnt > 0) seen = seeTask(Cfg.LOAD_GRACE)
                    if (seen != null) {
                        if (all != null && all.key != tab.key) {
                            clickTabFast(usableTabs(b.snap()).firstOrNull { it.key == "all" } ?: all)
                            turnOnly = p
                            clickTabFast(usableTabs(b.snap()).firstOrNull { it.key == p } ?: tab)
                        }
                        pk = pollFor(900)
                    }
                }
                if (pk != null) return pk
            } finally { turnOnly = null }
        }
        lastTourEnd = order.lastOrNull()
        return null
    }

    // ---------------------------------------------------------------- limites / pauses par réseau
    fun isLimited(p: String?) = p != null && Prefs.pauseUntil(ctx, p) > now()
    fun limitLeftMs(p: String) = if (isLimited(p)) Prefs.pauseUntil(ctx, p) - now() else 0L

    fun parseWait(txt: String): Long? {
        val s = Ax.norm(txt)
        Regex("\\b(\\d{1,2}):(\\d{2}):(\\d{2})\\b").find(s)?.let { return (it.groupValues[1].toLong() * 3600 + it.groupValues[2].toLong() * 60 + it.groupValues[3].toLong()) * 1000 }
        Regex("\\b(\\d{1,3}):(\\d{2})\\b").find(s)?.let { return (it.groupValues[1].toLong() * 60 + it.groupValues[2].toLong()) * 1000 }
        Regex("\\b(\\d+)\\s*h(?:eures?)?\\b(?:\\s*(\\d+)\\s*(?:min|m)?)?").find(s)?.let { return (it.groupValues[1].toLong() * 3600 + (it.groupValues[2].toLongOrNull() ?: 0L) * 60) * 1000 }
        Regex("\\b(\\d+)\\s*min").find(s)?.let { return it.groupValues[1].toLong() * 60000 }
        Regex("\\b(\\d+)\\s*(?:secondes?|sec|s)\\b").find(s)?.let { return it.groupValues[1].toLong() * 1000 }
        return null
    }

    class LimitInfo(val ms: Long?)
    fun limitInfo(text: String, timeAlone: Boolean): LimitInfo? {
        val n = Ax.norm(text)
        if (n.isEmpty() || n.length > 420) return null
        if (n.contains("verification") && !Regex("limite|pause").containsMatchIn(n)) return null
        if (Cfg.TASK_TIMER_RE.containsMatchIn(n) && !Regex("limite atteinte|limit reached|quota atteint").containsMatchIn(n)) return null
        val ms = parseWait(n)
        if (Cfg.LIMIT_HARD.containsMatchIn(n) || (ms != null && (timeAlone || Cfg.LIMIT_SOFT.containsMatchIn(n)))) return LimitInfo(ms)
        return null
    }

    /** src = "site" (chronomètre affiché par le site) ou "bot" (limite de tâches du bot) */
    fun setLimit(p: String?, ms: Long?, src: String) {
        if (p == null) return
        if (src != "bot" && (ms == null || ms == 0L)) return          // limite du site sans durée lisible : aucune pause devinée
        val wait = if (src != "bot") Math.min(ms!!, 60 * 60000L) else (ms ?: 0L)
        val until = now() + wait + 2000
        val cur = Prefs.pauseUntil(ctx, p)
        if (cur > now() && Math.abs(cur - until) < 3000) return
        if (cur > now() && src == "bot" && cur >= until) return
        Prefs.setPauseInfo(ctx, p, until, src, now())
        Prefs.setPausedFor(ctx, p, true)                // quota rechargé 5 s avant la fin
        // le réseau en limite est DÉSACTIVÉ automatiquement ; il sera réactivé tout seul à la fin de sa limite
        if (Prefs.enabled(ctx, p) && !Prefs.userOff(ctx, p)) { Prefs.setEnabled(ctx, p, false); Prefs.setAutoOff(ctx, p, true) }
        if (src != "bot") status(lab(p) + " : limite du site " + ((ms ?: 0L) / 1000) + " s (réseau ignoré, les autres continuent)")
    }

    private fun bannerLimits(s: Snap): List<Pair<String, Long?>> {
        val out = ArrayList<Pair<String, Long?>>()
        for (e in s.leafBySub(Cfg.BANNER_RE, 200)) {
            var el: Nd = e
            var txt = e.sub ?: ""
            var plat = platInText(txt)
            var i = 0
            while (i < 3 && plat == null && el.parent != null) {
                el = el.parent!!
                val t = el.sub ?: break
                if (t.length > 160) break
                txt = t; plat = platInText(t); i++
            }
            if (plat == null) continue
            val ps = el.parent?.sub
            if (parseWait(txt) == null && ps != null && ps.length < 160 && platInText(ps) == plat) txt = ps
            if (priceRe.containsMatchIn(txt)) continue
            val info = limitInfo(txt, false) ?: continue
            out.add(plat to info.ms)
        }
        return out
    }

    private fun reenableNets() {
        for (p in NETS) {
            if (!Prefs.autoOff(ctx, p) || isLimited(p)) continue
            if (Prefs.userOff(ctx, p)) { Prefs.setAutoOff(ctx, p, false); continue }      // désactivé à la main : jamais réactivé
            Prefs.setAutoOff(ctx, p, false)
            Prefs.setEnabled(ctx, p, true)                // limite finie : réseau réactivé + quota rechargé
            tabsTried.clear()
            refillNet(p)
            status(lab(p) + " : limite terminée → réseau réactivé")
        }
    }

    fun scanLimits(s: Snap) {
        for (p in NETS) if (Prefs.pauseUntil(ctx, p) in 1..now()) Prefs.clearPause(ctx, p)
        reenableNets()
        val banners = bannerLimits(s)
        for (t in networkTabs(s)) {
            if (t.key == "all" || t.locked) continue
            val box = t.nd.clickTarget() ?: t.nd
            val info = limitInfo(box.sub ?: t.nd.sub ?: "", true)
            if (info != null) setLimit(t.key, info.ms, "site")
            else if (Prefs.pauseSrc(ctx, t.key) == "site" && isLimited(t.key) && now() - Prefs.pauseAt(ctx, t.key) > 4000 && banners.none { it.first == t.key }) {
                Prefs.clearPause(ctx, t.key)               // le chronomètre du site a disparu : limite levée tout de suite
            }
        }
        for (bn in banners) setLimit(bn.first, bn.second, "site")
        // fin de pause : le quota est rechargé 5 s avant
        for (p in NETS) if (isLimited(p) && Prefs.pausedFor(ctx, p) && Prefs.pauseUntil(ctx, p) - now() <= 7000) refillNet(p)
    }

    /** Rechargement du quota du réseau (lot remis à 0 ; les totaux ne bougent pas) */
    fun refillNet(p: String) {
        Prefs.setPausedFor(ctx, p, false)
        Prefs.setLot(ctx, p, 0)
        val lim = Prefs.limit(ctx, p)
        status(lab(p) + " : quota rechargé 0/" + (if (lim > 0) lim.toString() else "∞") + " (limite " + Prefs.pause(ctx, p) + " min) – reprise imminente")
    }

    /** limite atteinte (ou abaissée) : ce réseau est mis en pause tout de suite, les autres continuent */
    fun checkPlatformPause(p: String) {
        val n = Prefs.lot(ctx, p)
        val lim = Prefs.limit(ctx, p)
        if (Prefs.pausedFor(ctx, p) && !isLimited(p)) { refillNet(p); return }
        if (lim > 0 && n > 0 && n >= lim && !isLimited(p)) {
            setLimit(p, Prefs.pause(ctx, p) * 60000L, "bot")
            Prefs.setPausedFor(ctx, p, true)
            status(lab(p) + " : " + n + " tâches → en pause " + Prefs.pause(ctx, p) + " min (les autres réseaux continuent)")
        }
    }

    fun waitForUnlimited() {
        while (running) {
            val s = b.snap()
            scanLimits(s)
            if (freePlatforms(s).isNotEmpty()) return
            val on = NETS.filter { (isNetOn(it) || Prefs.autoOff(ctx, it)) && isLimited(it) }
            val left = if (on.isNotEmpty()) on.minOf { limitLeftMs(it) } else 0L
            status(if (on.isNotEmpty()) "tous les comptes en pause · reprise " + fmtTime(Math.max(0, left) / 1000 + 1) else "aucun réseau coché – coche-en un")
            updateHud(s)
            sleep(1000)
        }
    }

    // ---------------------------------------------------------------- solde / gains
    private val balPatterns = listOf(
        "solde" to Regex("solde\\s*[:：]?\\s*[$]?\\s*([0-9]+[.,][0-9]{2,6})"),
        "portefeuille" to Regex("portefeuille\\s*[:：]?\\s*[$]?\\s*([0-9]+[.,][0-9]{2,6})"),
        "balance" to Regex("balance\\s*[:：]?\\s*[$]?\\s*([0-9]+[.,][0-9]{2,6})"),
        "today" to Regex("aujourd.?hui\\s*[$]?\\s*([0-9]+[.,][0-9]{2,6})"),
        "dot" to Regex("[$]\\s*([0-9]+[.,][0-9]{3,6})\\s*[·•|]"))

    fun readBalance(s: Snap): Pair<Double, String>? {
        val t = s.text
        for ((src, re) in balPatterns) {
            val m = re.find(t) ?: continue
            val v = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: continue
            return v to src
        }
        return null
    }

    /** Gagné = max(gains des tâches envoyées, hausse réelle du solde lu sur le site) ; Solde = solde de départ + Gagné */
    fun updateBalance(s: Snap) {
        val r = readBalance(s)
        val earned = Prefs.earned(ctx)
        var start = Prefs.startBalance(ctx)
        val oldGain = Prefs.gain(ctx)
        if (r != null) {
            if (start == null) { start = r.first; Prefs.setStartBalance(ctx, start); Prefs.setBalSrc(ctx, r.second) }
            else if (Prefs.balSrc(ctx) != null && Prefs.balSrc(ctx) != r.second) {
                start = r.first - (if (oldGain > 0) oldGain else earned); Prefs.setStartBalance(ctx, start); Prefs.setBalSrc(ctx, r.second)
            } else if (r.first < start - 1e-9) { start = r.first - oldGain; Prefs.setStartBalance(ctx, start) }
        }
        val siteGain = if (r != null && start != null) Math.max(0.0, r.first - start) else 0.0
        val gain = Math.max(earned, siteGain)
        Prefs.setGain(ctx, gain)
        b.hudGain = String.format(Locale.US, "%.4f", gain)
        b.hudBalance = if (start != null) String.format(Locale.US, "%.4f", start + gain) else if (r != null) String.format(Locale.US, "%.4f", r.first) else "?"
    }

    private var lastHud = 0L
    /** met à jour la ligne « Onglets » et le solde de la fenêtre du bot */
    fun updateHud(s: Snap) {
        if (now() - lastHud < 1500) return
        lastHud = now()
        try {
            val tabs = networkTabs(s)
            val scan = usableTabs(s).map { lab(it.key) }
            b.hudTabs = if (tabs.isNotEmpty())
                "Onglets : " + tabs.joinToString(" · ") { t ->
                    val left = if (t.key == "all") 0L else limitLeftMs(t.key)
                    val off = t.key != "all" && !isNetOn(t.key)
                    (if (t.locked) "🔒" else if (off) "✗" else if (left > 0) "⏸" else "✓") + lab(t.key) + " " + t.count + (if (left > 0) " " + fmtTime((left + 999) / 1000) else "")
                } + (if (scan.isNotEmpty()) " ▶ balayage : " + scan.joinToString(" + ") else " ▶ aucun réseau autorisé")
            else "Onglets : non détectés"
            updateBalance(s)
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- panneau de la tâche active / bandeaux « tâche en cours »
    class PanelTask(val platform: String, val kind: String)
    class ProgBar(val leaf: Nd, val btn: Nd?)
    private val anchorRe = Regex("annuler la tache|ouvrez le profil|ouvrez la publication|ajoutez une capture")
    private val anchorRe2 = Regex("annuler la tache|ouvrez le profil|ajoutez une capture")

    fun findPanelBox(s: Snap): Nd? {
        val anchor = s.first { it.label.length < 80 && anchorRe.containsMatchIn(it.label) } ?: return null
        var box: Nd? = anchor; var best: Nd? = null; var i = 0
        while (box != null && i < 14) { if (box.sub == null) break; best = box; box = box.parent; i++ }
        return best
    }
    private fun kindOf(w: String) = if (w.startsWith("commentaire")) "comment" else if (w.startsWith("abonnement") || w == "follow") "subscribe" else "like"
    private fun platOf(w: String) = if (w.contains("tik")) "tiktok" else w

    /** réseau / type de la tâche affichée dans le panneau (« Abonnement sur TikTok ») */
    fun readPanelTask(s: Snap): PanelTask? {
        val anchor = s.first { it.label.length < 80 && anchorRe2.containsMatchIn(it.label) } ?: return null
        var box: Nd? = anchor; var i = 0
        while (box != null && i < 14) {
            val t = box.sub ?: break
            if (t.length > 1500) break
            val m = Cfg.PANEL_TITLE_RE.find(t)
            if (m != null) return PanelTask(platOf(m.groupValues[2]), kindOf(m.groupValues[1]))
            box = box.parent; i++
        }
        return null
    }

    private val badBtn = Regex("annul|cancel|abandon|fermer|close|^(x|×)$")
    fun findProgressBar(s: Snap): ProgBar? {
        val leaf = s.leafBySub(Cfg.PROGRESS_RE, 220).firstOrNull { !Cfg.NO_PROGRESS_RE.containsMatchIn(it.sub ?: "") } ?: return null
        var btn: Nd? = null; var box: Nd? = leaf; var i = 0
        while (box != null && btn == null && i < 5) {
            val t = box.sub ?: break
            if (t.length > 320) break
            btn = (listOf(box) + box.descendants()).firstOrNull { it.clickable && s.present(it) && it.enabled && !badBtn.containsMatchIn(it.sub ?: it.label) }
            box = box.parent; i++
        }
        if (btn == null && leaf.clickTarget() != null) btn = leaf
        return ProgBar(leaf, btn)
    }
    private val contRe = Regex("^(continuer|reprendre|poursuivre|continue|resume|ouvrir l'autre tache|ouvrir la tache en cours)\\b")
    private val contPage = Regex("tache(s)? en cours|vous avez une tache|tache non terminee")
    fun findContinue(s: Snap): Nd? {
        val bar = findProgressBar(s)
        if (bar?.btn != null) return bar.btn
        if (!contPage.containsMatchIn(s.text)) return null
        return s.first { it.label.length < 40 && contRe.containsMatchIn(it.label) && it.clickTarget() != null }
    }
    private val topRe = Regex("^(continuer|reprendre|poursuivre|voir (la )?tache|ouvrir (la )?tache|aller (a|dans|vers) mes taches|voir dans mes taches|mes taches)\\b")
    fun findTopContinue(s: Snap): Nd? {
        findContinue(s)?.let { return it }
        return s.first { it.label.length < 45 && it.rect.top < s.sh * 0.35 && topRe.containsMatchIn(it.label) && it.clickTarget() != null }
    }
    fun findOtherTask(s: Snap): Nd? {
        val c = findContinue(s) ?: return null
        return if (Regex("autre tache|ouvrir l'autre").containsMatchIn(c.label + " " + s.text) && Regex("autre tache en cours|autre tache").containsMatchIn(s.text)) c else null
    }
    fun readBannerTask(s: Snap): BannerTask? {
        val btn = findContinue(s) ?: return null
        var box: Nd? = btn; var i = 0
        while (box != null && i < 6) {
            val t = box.sub ?: break
            if (t.length > 420) break
            val m = Cfg.PANEL_TITLE_RE.find(t)
            if (m != null) return BannerTask(btn, t, platOf(m.groupValues[2]), kindOf(m.groupValues[1]))
            box = box.parent; i++
        }
        return null
    }
    private fun known(k: String) = k == "comment" || k == "like" || k == "subscribe"
    fun isStaleBanner(bt: BannerTask?, job: Job?): Boolean {
        if (bt == null || job == null) return false
        if (bt.platform != job.platform) return true
        return known(job.kind) && known(bt.kind) && bt.kind != job.kind
    }

    private val inProgRe = Regex("en cours|a soumettre|a verifier|en attente|capture")
    private val inProgRe2 = Regex("abonnement|commentaire|j'aime|like")
    /** carte « en cours » dans Mes tâches */
    fun findInProgressCard(s: Snap, job: Job?): Nd? {
        val set = s.all.filter { s.present(it) && it.sub != null && it.sub!!.length in 10..500 && inProgRe.containsMatchIn(it.sub!!) && inProgRe2.containsMatchIn(it.sub!!) }.toHashSet()
        val leaf = set.filter { n -> n.kids.none { it in set } }
        val pref = leaf.firstOrNull { job?.platform != null && (it.sub ?: "").contains(job.platform) }
        return pref ?: leaf.firstOrNull()
    }

    fun pageLooksLikeActiveTask(s: Snap): Boolean {
        if (findStart(s) != null) return false
        if (Regex("ouvrez le profil|ouvrir le profil|confirmez votre|verifier mon abonnement|le lien ne fonctionne pas|ajouter.*capture|envoyer pour verification|places restantes").containsMatchIn(s.text.take(3000))) return true
        return findVerifyBtn(s) != null || findBtn(s, Cfg.VALIDATE) != null || findBtn(s, Cfg.BROKEN) != null || findBtn(s, Cfg.KEEP) != null
    }

    // ---------------------------------------------------------------- navigation pr.social
    fun gotoMyTasks() {
        val s = b.snap()
        val nav = s.first { it.label.length < 30 && it.label.startsWith("mes taches") && it.clickTarget() != null }
        if (nav != null) {
            b.click(nav); pageHint = "my"
            until(3000, 80) { x -> if (onMyTasksPage(x)) true else null }
        } else { b.openUrl(Cfg.MY_URL); pageHint = "my"; sleep(3000) }
    }

    fun goTasksTab() {
        val s = b.snap()
        val nav = s.first { it.label.length < 25 && Regex("^taches?$").matches(it.label.replace(Regex("\\d+"), "").trim()) && it.clickTarget() != null }
        pageHint = "tasks"
        if (nav != null) { b.click(nav); until(2500, 80) { x -> if (!onMyTasksPage(x)) true else null } }
        if (onMyTasksPage(b.snap())) { b.openUrl(Cfg.LIST_URL); sleep(2500) }
    }

    fun recoverToList() {
        status("retour à la liste…")
        val s = b.snap()
        if (s.url.isNotEmpty() && !s.url.contains("pr.social")) { b.openUrl(Cfg.LIST_URL); sleep(3000); return }
        // tirer vers le bas depuis le haut de la page = rechargement
        b.scrollPage(false, s); b.scrollPage(false)
        b.swipe(b.sw / 2f, b.sh * 0.30f, b.sw / 2f, b.sh * 0.75f, 350)
        sleep(2800)
    }

    // ---------------------------------------------------------------- annulation d'une tâche (« Annuler la tâche » → « Oui, annuler »)
    private fun isYesCancel(t: String) = t.length < 30 && Regex("^(oui|yes)\\b").containsMatchIn(t)
    private fun isCancelTxt(t: String) = !t.contains('?') && !isYesCancel(t) && (t == "annuler la tache" || t == "annuler" || t == "cancel task" || t == "cancel the task" ||
        (t.length < 50 && Regex("annuler (la|le|cette|ma) ?tache").containsMatchIn(t)))
    private fun sigs(s: Snap): Set<String> = s.all.filter { s.present(it) && it.label.isNotEmpty() }.map { it.label + "@" + it.rect.left + "," + it.rect.top }.toHashSet()
    private fun sig(n: Nd) = n.label + "@" + n.rect.left + "," + n.rect.top

    private fun findCancel(s: Snap): Nd? {
        val c = s.list { isCancelTxt(it.label) && it.label.length < 60 }
        val leaf = c.filter { n -> n.kids.none { it in c } }
        return leaf.sortedWith(compareByDescending<Nd> { it.rect.bottom }.thenByDescending { it.rect.right }).firstOrNull()
    }
    private fun findConfirm(s: Snap, before: Set<String>): Nd? {
        val rank = mapOf("oui" to 0, "yes" to 0, "confirmer" to 1, "confirm" to 1, "valider" to 2, "ok" to 3)
        val c = s.list { it.label.length < 40 && !isCancelTxt(it.label) }
        val leaf = c.filter { n -> n.kids.none { it in c } }
        val hits = leaf.map { it to (if (isYesCancel(it.label)) "oui" else it.label) }.filter { it.second in rank }
            .filter { rank[it.second]!! <= 1 || sig(it.first) !in before }
        return hits.sortedBy { rank[it.second]!! }.firstOrNull()?.first
    }

    fun cancelCurrentTask(): Boolean {
        status("annulation de la tâche…")
        var did = false
        for (attempt in 0 until 3) {
            if (!running) break
            var s = b.snap()
            val cancel = findCancel(s)
            if (cancel == null && attempt > 0 && findConfirm(s, emptySet()) == null) break
            val before = sigs(s)
            var yes = findConfirm(s, before)        // « Oui, annuler » est souvent déjà affiché sous « Annuler cette tâche ? »
            if (yes == null && cancel != null) { b.click(cancel); did = true; sleep(300) }
            val t0 = now()
            while (yes == null && now() - t0 < 1800 && running) { s = b.snap(); yes = findConfirm(s, before); if (yes != null) break; sleep(100) }
            if (yes != null) { b.click(yes); did = true; sleep(900) }
            s = b.snap()
            if (findCancel(s) == null && findConfirm(s, sigs(s)) == null) break        // boutons disparus = tâche annulée
            sleep(400)
        }
        return did
    }

    /** annule la tâche précédente qui ne correspond pas à celle qu'on vient de prendre */
    fun cancelStaleTask(bt: BannerTask): Boolean {
        status("tâche précédente (" + bt.platform + " · " + bt.kind + ") ≠ tâche prise → annulation")
        if (bt.btn != null) {
            b.click(bt.btn)
            until(6000, 100) { s -> if (onMyTasksPage(s) || activePanel(s)) true else null }
            sleep(250)
        }
        var s = b.snap()
        if (!Regex("annuler la tache").containsMatchIn(s.text)) {          // Mes tâches : ouvrir la carte « En cours »
            val leaf = until(3000, 100) { findInProgressCard(it, null) }
            if (leaf != null) { b.click(leaf); until(4000, 100) { x -> if (Regex("annuler la tache").containsMatchIn(x.text)) true else null } }
        }
        s = b.snap()
        val pi = readPanelTask(s)       // sécurité : on n'annule que si le panneau ouvert est bien la tâche précédente
        if (pi != null && !(pi.platform == bt.platform && (pi.kind == bt.kind || bt.kind.isEmpty()))) return false
        val did = cancelCurrentTask()
        goTasksTab()
        return did
    }

    // ---------------------------------------------------------------- reprise d'une tâche perdue
    private var lastResume = 0L
    private var resumeCount = 0
    fun resumeLostTask(force: Boolean = false, opened: Boolean = false): Boolean {
        val btn = if (opened) null else findContinue(b.snap())
        if (btn == null && !force && !opened) return false
        if (now() - lastResume > 5 * 60000) resumeCount = 0
        if (resumeCount >= (if (force) 6 else 3) || (!opened && now() - lastResume < (if (force) 4000 else 15000))) return false
        lastResume = now(); resumeCount++
        if (opened) {
            // l'autre tâche est déjà ouverte : on continue directement dessus
        } else if (btn != null) {
            status("tâche en cours détectée → Continuer")
            b.click(btn)
            until(6000, 100) { s -> if (onMyTasksPage(s) || activePanel(s)) true else null }
            sleep(500)
        } else { status("vérification dans Mes tâches…"); gotoMyTasks() }
        if (!activePanel(b.snap())) {           // Mes tâches : ouvrir la carte « En cours »
            val leaf = until(3000, 150) { findInProgressCard(it, null) }
            if (leaf != null) { b.click(leaf); until(4000, 100) { s -> if (activePanel(s)) true else null } }
        }
        val pi = readPanelTask(b.snap())
        if (pi == null) { goTasksTab(); return false }
        val platform = pi.platform; val kind = pi.kind
        if (platform == "tiktok" && kind == "like") {          // like TikTok déjà ouvert côté site : on ne le fait pas, on l'annule
            status("like TikTok ignoré → tâche annulée")
            cancelCurrentTask(); goTasksTab(); return true
        }
        val flow = Cfg.flow(platform, kind)
        val job = Job("resume-" + now(), platform, kind, 0.0, null)
        job.stage = Math.max(0, flow.indexOf("link"))
        job.viaMy = true; job.resumed = true
        if (kind == "comment" && flow.indexOf("copy") >= 0) job.stage = flow.indexOf("copy")      // commentaire : le texte est copié avant « link »
        status("reprise de la tâche $platform ($kind)")
        try {
            val finished = runJob(job)
            if (finished) { checkPlatformPause(job.platform); goTasksTab() }
        } catch (e: JobFail) {
            status("reprise échouée : " + e.message)
            proof.clear()
            goTasksTab()
        }
        return true
    }

    // ---------------------------------------------------------------- liens vers le réseau social
    private val badHost = Regex("(^|\\.)(t\\.me|telegram\\.(me|org)|discord\\.(com|gg)|whatsapp\\.com|wa\\.me)$")
    fun hostOf(u: String): String = try { java.net.URI(if (u.startsWith("http")) u else "https://$u").host?.lowercase() ?: "" } catch (_: Exception) { "" }
    fun isBadHref(u: String) = badHost.containsMatchIn(hostOf(u))
    fun isSocialUrl(u: String) = Cfg.HOST_URL.values.any { it.containsMatchIn(hostOf(u)) } && !isBadHref(u)
    private fun directProfileUrl(job: Job): String? {
        val h = job.handle?.removePrefix("@") ?: return null
        return when (job.platform) { "instagram" -> "https://www.instagram.com/$h/"; "tiktok" -> "https://www.tiktok.com/@$h"; else -> null }
    }
    private val wordRe = mapOf("instagram" to "instagram|instagr\\.am", "tiktok" to "tiktok", "youtube" to "youtube|youtu\\.be", "snapchat" to "snapchat")
    private val urlTxt = mapOf("instagram" to "(?:instagram\\.com|instagr\\.am)", "tiktok" to "tiktok\\.com", "youtube" to "(?:youtube\\.com|youtu\\.be)", "snapchat" to "snapchat\\.com")

    private fun extractUrl(n: Nd, platform: String): String? {
        if (n.href.isNotEmpty() && Cfg.HOST_URL[platform]!!.containsMatchIn(hostOf(n.href)) && !isBadHref(n.href)) return n.href
        val re = Regex("(?:https?://)?(?:[a-z0-9-]+\\.)*" + urlTxt[platform] + "/[^\\s\"'<>…]+", RegexOption.IGNORE_CASE)
        val m = re.find(n.raw) ?: return null
        return if (m.value.startsWith("http", true)) m.value else "https://" + m.value
    }

    fun findSocialLinkBase(s: Snap, platform: String, wide: Boolean): Link? {
        val host = Cfg.HOST_URL[platform] ?: return null
        val panel = findPanelBox(s)
        if (panel == null && !wide) return null            // pas de panneau de tâche ouvert : on ne clique AUCUN lien
        fun pick(l: List<Nd>): Nd? = l.firstOrNull { panel != null && it.isInside(panel) } ?: l.firstOrNull()
        val anchors = s.all.filter { s.present(it) && it.href.isNotEmpty() && host.containsMatchIn(hostOf(it.href)) && !isBadHref(it.href) }
        pick(anchors)?.let { return Link(it, it.href, "href") }
        val loose = Regex("(" + wordRe[platform] + ")\\.c")
        val els = s.all.filter { s.present(it) && it.label.length < 200 && loose.containsMatchIn(it.label) }
        val leaves = els.filter { e -> e.kids.none { it in els } }
        val inP = if (panel != null) leaves.filter { it.isInside(panel) } else emptyList()
        val leaf = if (inP.isNotEmpty()) inP.maxByOrNull { it.rect.left } else if (panel != null && !wide) null else leaves.maxByOrNull { it.rect.left }
        if (leaf != null) return Link(leaf.clickTarget() ?: leaf, extractUrl(leaf, platform), "texte")
        // le site n'affiche pas l'adresse : bouton « Ouvrir le lien / le profil / la vidéo / la publication »
        val openRe = Regex("^(ouvrir|open|aller|acceder)( le| au| la| a la)? ?(lien|profil|link|profile|video|publication|post)?\\b|(ouvrir|open) (le |la )?(lien|profil|link|profile|video|publication|post)")
        val btns = s.list { it.label.length < 60 && openRe.containsMatchIn(it.label) && it.clickTarget() != null }
        val inB = if (panel != null) btns.filter { it.isInside(panel) } else emptyList()
        val ob = inB.firstOrNull() ?: (if (panel != null && !wide) null else btns.firstOrNull())
        if (ob != null) return Link(ob.clickTarget() ?: ob, null, "bouton ouvrir")
        return null
    }

    fun findCopyBtn(s: Snap, root: Nd?): Nd? {
        val pool = if (root != null) root.descendants().filter { s.present(it) } else s.list { true }
        for (el in pool) {
            val al = el.ld
            if (Regex("copier|copie|copy|clipboard|copiar").containsMatchIn(al) || el.lt == "copier" || el.lt == "copie" || el.lt == "copy") return el.clickTarget() ?: el
        }
        return null
    }

    /** Commentaire : le lien à suivre est celui situé juste EN DESSOUS du texte à copier */
    fun findSocialLink(s: Snap, platform: String, wide: Boolean, job: Job?): Link? {
        val base = findSocialLinkBase(s, platform, wide)
        if (job == null || job.kind != "comment") return base
        val panel = findPanelBox(s)
        val cb = (if (panel != null) findCopyBtn(s, panel) else null) ?: return base
        val host = Cfg.HOST_URL[platform]!!
        val loose = Regex("(" + wordRe[platform] + ")\\.c")
        val pool = (panel?.descendants() ?: ArrayList()).filter { s.present(it) && it.rect.top >= cb.rect.top - 2 && it !== cb && !it.isInside(cb) && !cb.isInside(it) }
            .filter { (it.href.isNotEmpty() && host.containsMatchIn(hostOf(it.href)) && !isBadHref(it.href)) || (it.label.length < 200 && loose.containsMatchIn(it.label)) }
        val leaves = pool.filter { e -> e.kids.none { it in pool } }.sortedBy { it.rect.top }
        val el = leaves.firstOrNull() ?: return base
        val url = extractUrl(el, platform) ?: base?.url
        return Link(el.clickTarget() ?: el, url, "sous le texte copié")
    }

    // ---------------------------------------------------------------- zone de preuve (capture)
    fun findZone(s: Snap): Nd? {
        val c = s.list { it.label.length in 10..220 && Cfg.ZONE_RE.containsMatchIn(it.label) }
        return c.firstOrNull { n -> n.kids.none { it in c } }
    }
    fun findAddBtn(s: Snap): Nd? {
        val c = s.list { it.label.length in 3..119 && Cfg.ADD_RE.containsMatchIn(it.label) && !Cfg.NOT_RE.containsMatchIn(it.label) && it.clickTarget() != null }
        return c.minByOrNull { it.label.length }
    }
    fun findSendBtn(s: Snap): Nd? {
        val c = s.list { it.label.length in 3..119 && it.clickTarget() != null && Cfg.SEND_RE.containsMatchIn(it.label) && !Cfg.ADD_RE.containsMatchIn(it.label) && !Cfg.NOT_RE.containsMatchIn(it.label) }
            .sortedBy { it.label.length }
        return c.firstOrNull { it.enabled } ?: c.firstOrNull()
    }
    private fun findBottomBtn(s: Snap): Nd? {
        val z = findZone(s)
        val c = s.list { (it.cls.contains("Button") || it.clickable) && it.label.length in 3..119 && !Cfg.NOT_RE.containsMatchIn(it.label) && it.w >= b.dp(100) && (z == null || it.rect.top >= z.rect.top - 4) }
        return c.maxByOrNull { it.rect.top }
    }
    /** compteur « N capture(s) » affiché par le site près de la zone : 0 = le site n'a rien reçu */
    fun proofCount(s: Snap): Int? {
        var el: Nd? = findZone(s); var i = 0
        while (el != null && i < 6) {
            val t = el.sub ?: break
            if (t.length > 700) break
            Cfg.COUNT_RE.find(t)?.let { return it.groupValues[1].toInt() }
            el = el.parent; i++
        }
        return Cfg.COUNT_RE.find(s.text)?.groupValues?.get(1)?.toInt()
    }
    fun proofDone(s: Snap): Boolean {
        val t = findPanelBox(s)?.sub ?: ""
        return Cfg.PROOF_RE.containsMatchIn(t)
    }
    private fun pause() { sleep(20L + (Math.random() * 40).toLong()) }

    // ---------------------------------------------------------------- étapes d'une tâche
    private fun panelMismatch(job: Job): String? {
        for (i in 0 until 2) {
            val pi = readPanelTask(b.snap()) ?: return null
            val kindBad = known(job.kind) && pi.kind != job.kind
            if (pi.platform == job.platform && !kindBad) return null
            if (i == 0) sleep(350) else return job.platform + "/" + job.kind + " ≠ panneau " + pi.platform + "/" + pi.kind
        }
        return null
    }

    private fun started(s: Snap) = findStart(s) != null || activePanel(s) || findOtherTask(s) != null || placesTaken(s) || verifPending(s)

    private fun stOpen(job: Job) {
        var target: Nd? = if (picked != null && pickedId == job.id) picked else null
        if (target == null) target = collect(b.snap()).firstOrNull { it.id == job.id }?.nd
        if (target != null) {
            // rafales de clics très rapprochés sur la tâche choisie (le site ignore souvent les premiers)
            val bursts = if (job.platform == "youtube") 4 else 3
            if (target.clickTarget() == null) b.tap(target)
            for (bi in 0 until bursts) {
                if (!running) return
                for (i in 0 until 4) { b.clickFast(target); sleep(28) }
                val deadline = now() + 1100
                var s = b.snap()
                while (running && now() < deadline && !started(s)) { sleep(50); s = b.snap() }
                if (started(s)) break
                val t2 = collect(s).firstOrNull { it.id == job.id } ?: break      // la carte a disparu : « Commencer » prend le relais
                target = t2.nd
            }
            picked = null
            return
        }
        val s = b.snap()
        if (placesTaken(s) || verifPending(s)) { recoverFromBlockedScreen(); fail("écran bloqué – tâche suivante") }
        if (findStart(s) == null) fail("tâche introuvable")
    }

    private class Sig(val kind: String, val nd: Nd?)

    private fun stStart(job: Job) {
        val r = until(7000, 80) { s ->
            if (placesTaken(s) || verifPending(s)) Sig("BLOCKED", null)
            else if (findOtherTask(s) != null) Sig("OTHER", null)
            else { val st = findStart(s); if (st != null) Sig("START", st) else if (activePanel(s)) Sig("ACTIVE", null) else null }
        }
        if (r?.kind == "OTHER") {
            val ob = readBannerTask(b.snap())
            if (ob != null && isStaleBanner(ob, job)) {
                if (cancelStaleTask(ob)) { unmarkAttempted(job.id); fail("CANCELOLD:ancienne tâche annulée") }
            }
            status(job.platform + " · autre tâche en cours → « Ouvrir l'autre tâche »")
            b.click(findOtherTask(b.snap()))
            until(6000, 100) { s -> if (findOtherTask(s) == null) true else null }
            sleep(500)
            fail("RESUME:autre tâche en cours")
        }
        if (r?.kind == "BLOCKED") { recoverFromBlockedScreen(); fail("écran bloqué – tâche suivante") }
        social.expect = job.platform
        if (r?.kind == "START") {
            // plusieurs clics rapprochés sur « Commencer » ; arrêt dès que la tâche démarre
            var sb: Nd? = r.nd
            for (i in 0 until 6) {
                if (!running) break
                if (sb == null || !(try { sb.node.refresh() } catch (_: Exception) { false })) { sb = findStart(b.snap()); if (sb == null) break }
                if (i == 0) b.click(sb) else b.clickFast(sb)
                sleep(35)
                if (i >= 1) { val s = b.snap(); if (findOtherTask(s) != null || placesTaken(s)) break }
            }
        } else if (r?.kind == "ACTIVE") {
            status(job.platform + " · tâche commencée")
        } else {
            val s = b.snap()
            if (pageLooksLikeActiveTask(s) || findSocialLink(s, job.platform, false, null) != null || directProfileUrl(job) != null) status(job.platform + " · tâche déjà ouverte")
            else fail("bouton Commencer introuvable")
        }
        // YouTube et TikTok commentaire : la tâche apparaît dans « Mes tâches » dès « Commencer »
        val viaMy = job.platform == "youtube" || (job.platform == "tiktok" && job.kind == "comment")
        if (viaMy) {
            status(job.platform + " · clic sur l'onglet « Mes tâches »")
            if (!onMyTasksPage(b.snap())) gotoMyTasks()
            if (!onMyTasksPage(b.snap())) { val tc = findTopContinue(b.snap()); if (tc != null) { b.click(tc); until(3000, 60) { x -> if (onMyTasksPage(x)) true else null } } }
            job.viaMy = true
            val card = until(4000, 150) { findInProgressCard(it, job) }
            if (card != null) { b.click(card); until(4000, 150) { x -> if (findPanelBox(x) != null && activePanel(x)) true else null } }
            else until(2000, 150) { x -> if (activePanel(x)) true else null }
        } else {
            // bandeau d'une AUTRE tâche (réseau / type différent) : on l'annule
            var stale: BannerTask? = null
            val cont = until(700, 60) { s ->
                val bt = readBannerTask(s)
                if (bt != null && isStaleBanner(bt, job)) { stale = bt; bt.btn } else findContinue(s)
            }
            if (stale != null) {
                sleep(200)
                val again = readBannerTask(b.snap())
                if (again != null && isStaleBanner(again, job)) {
                    if (cancelStaleTask(again)) { unmarkAttempted(job.id); fail("CANCELOLD:ancienne tâche annulée") }
                    fail("RESUME:tâche précédente non annulable")
                }
            }
            if (cont != null) {
                status(job.platform + " · tâche en cours → onglet « Mes tâches »")
                b.click(cont)
                until(5000, 100) { s -> if (onMyTasksPage(s) || activePanel(s)) true else null }
                sleep(400)
                job.viaMy = true
                if (!activePanel(b.snap())) {
                    val leaf = until(4000, 150) { findInProgressCard(it, job) }
                    if (leaf != null) { b.click(leaf); until(4000, 100) { x -> if (activePanel(x)) true else null } }
                }
            }
        }
        failIfLimited()
        val s2 = b.snap()
        if (placesTaken(s2) || verifPending(s2)) { recoverFromBlockedScreen(); fail("écran bloqué – tâche suivante") }
    }

    private fun failIfLimited() {
        // la limite d'un réseau ne doit JAMAIS annuler la tâche d'un autre réseau déjà prise : on note seulement la pause
        for (bn in bannerLimits(b.snap())) setLimit(bn.first, bn.second, "site")
    }

    private fun stCopy(job: Job) {
        status(job.platform + " · copie du texte")
        val t0 = now()
        while (running && now() - t0 < 12000) {
            val s = b.snap()
            val cb = findCopyBtn(s, findPanelBox(s))
            if (cb != null) { b.click(cb); sleep(400); status("texte copié ✔"); return }
            sleep(250)
        }
        status("copie introuvable – suite")       // non bloquant
    }

    /** attend l'ouverture de la page du réseau (dans le navigateur) ; renvoie false si le délai est dépassé */
    private fun waitSocial(job: Job, ms: Long, url: String?): Boolean {
        val t0 = now()
        var appFixed = false
        while (running && now() - t0 < ms) {
            val s = b.snap()
            if (s.pkg in Cfg.APP_PKGS) {          // le lien s'est ouvert dans l'application du réseau : on revient et on force le navigateur
                if (!appFixed) { appFixed = true; b.back(); sleep(700); if (url != null) b.openUrl(url) }
                sleep(400); continue
            }
            if (isSocialPage(s, job.platform)) return true
            if (isSocialPage(s, null)) { b.back(); sleep(700); fail("RESUME:onglet d'un autre réseau pour une tâche " + job.platform) }
            sleep(120)
        }
        return false
    }

    private fun stLink(job: Job) {
        val plat = job.platform
        val t0 = now()
        if (isSocialPage(b.snap(), plat)) return
        while (running && now() - t0 < 18000) {
            val s = b.snap()
            if (isSocialPage(s, plat)) return
            val waited = now() - t0
            if (waited > 6000 && pageLooksLikeActiveTask(s) && findSocialLink(s, plat, true, job) == null && directProfileUrl(job) == null) {
                val needsShot = plat == "tiktok" || plat == "youtube" || plat == "snapchat"
                if (needsShot && proof.shot != null) {
                    status("$plat · tâche déjà en cours → Mes tâches (capture)")
                    job.stage = Cfg.flow(plat, job.kind).indexOf("upload") - 1
                    return
                }
            }
            val l = findSocialLink(s, plat, true, job)
            val direct = directProfileUrl(job)
            if (l != null || (waited > 5000 && direct != null)) {
                val url = l?.url ?: direct
                if (url != null) {
                    val key = normUrl(url)
                    if (Prefs.links(ctx).containsKey(key)) fail("doublon : lien déjà fait")
                    job.link = key
                }
                if (l != null) {
                    status("$plat · clic sur le lien")
                    b.click(l.nd)
                    if (waitSocial(job, 4500, url)) return
                }
                if (url != null && isSocialUrl(url)) {
                    status("$plat · ouverture directe du lien")
                    b.openUrl(url)
                    if (waitSocial(job, 9000, url)) return
                }
                fail("lien $plat : onglet non ouvert")
            }
            sleep(150)
        }
        fail("lien $plat introuvable")
    }

    /** ferme la page du réseau et revient sur pr.social */
    fun closeSocial() {
        for (i in 0 until 6) {
            if (!running) return
            val s = b.snap()
            if (s.pkg in BotService.BROWSERS && onPrPage(s)) return
            b.back(); sleep(1000)
        }
        val s = b.snap()
        if (!(s.pkg in BotService.BROWSERS && onPrPage(s))) { b.openUrl(Cfg.LIST_URL); sleep(2500) }
    }

    private fun stWait(job: Job) {
        val plat = job.platform
        status("$plat · action sociale…")
        val res = social.run(plat, job.kind)
        var gotShot = false
        if (res.needShot) { status("$plat · capture d'écran"); gotShot = proof.capture(plat) }
        closeSocial()
        sleep(300)
        if (!res.ok) {
            if (res.reason.startsWith("RESUME:")) fail(res.reason)
            val needsShot = job.kind == "comment" || job.kind == "like" || plat == "tiktok" || plat == "youtube" || plat == "snapchat"
            if (Regex("compte ou vid[eé]o introuvable|introuvable|indisponible").containsMatchIn(res.reason)) fail(res.reason)
            if (needsShot && !gotShot) fail(res.reason.ifEmpty { "action $plat non réalisée" })
            val s = b.snap()
            if (findVerifyBtn(s) != null || findBtn(s, Cfg.VALIDATE) != null) { status("suivi douteux – tentative Vérifier"); sleep(300); return }
            fail(res.reason.ifEmpty { "action sociale non réalisée" })
        }
        sleep(300)
    }

    private fun stBroken() {
        // TikTok : l'action est faite, la capture prise. On clique TOUJOURS « Le lien ne fonctionne pas », puis « Garder la tâche »
        status("TikTok · Le lien ne fonctionne pas")
        until(8000, 150) { s -> findVerifyBtn(s) ?: findSendBtn(s) ?: findBtn(s, Cfg.BROKEN) }
        val btn = until(8000, 250) { findBtn(it, Cfg.BROKEN) }
        if (btn == null) { status("« Le lien ne fonctionne pas » absent : on continue"); return }
        b.click(btn); sleep(500)
    }

    private fun stKeep() {
        status("TikTok · Garder la tâche")
        val btn = until(2500, 200) { s -> s.first { it.label.length < 30 && Regex("garder la tache|keep the task").containsMatchIn(it.label) && it.clickTarget() != null } ?: findBtn(s, Cfg.KEEP) }
        if (btn == null) { status("« Garder la tâche » absent : on continue"); return }
        b.click(btn); sleep(400)
    }

    private fun stUpload(job: Job) {
        // la capture a été prise dans la page du réseau de la tâche : ici on la DÉPOSE (sélecteur de photos) puis on l'ENVOIE
        val mm = panelMismatch(job)
        if (mm != null) { status("champ de dépôt d'une autre tâche → pas de photo, reprise de la bonne tâche"); proof.clear(); fail("RESUME:$mm") }
        val shot = proof.waitShot(5000) ?: failProof("capture manquante")
        var s = b.snap()
        if (findZone(s) == null && findAddBtn(s) == null) {                  // zone de dépôt absente → onglet « Mes tâches »
            status(job.platform + " · retour sur « Mes tâches » pour déposer la capture")
            if (!onMyTasksPage(s)) gotoMyTasks()
            if (findZone(b.snap()) == null && findAddBtn(b.snap()) == null) {
                val c2 = until(3000, 150) { findInProgressCard(it, job) }
                if (c2 != null) { b.click(c2); until(3000, 100) { x -> findZone(x) ?: findAddBtn(x) } }
            }
        }
        if (shot.platform != job.platform) failProof("capture d'un autre réseau (" + shot.platform + ")")
        status("capture · dépôt dans le site")
        var how: String? = null
        for (attempt in 0 until 2) {
            if (!running) break
            how = proof.attach()
            if (how != null) break
            sleep(700)
        }
        if (how == null) failProof("dépôt impossible")
        if (proofCount(b.snap()) == 0 && until(2500, 150) { x -> if (proofCount(x) != 0) true else null } == null) failProof("le site affiche toujours 0 capture dans la zone")
        status("capture déposée ($how)")
        sleep(350)
        // ENVOYER : gros bouton « Envoyer pour vérification »
        fun getSend(x: Snap): Nd? {
            val sb = findSendBtn(x)
            if (sb != null && sb.enabled) return sb
            val bb = findBottomBtn(x)
            return if (bb != null && bb.enabled && !Cfg.NOT_RE.containsMatchIn(bb.label)) bb else null
        }
        var sentOk = false
        var i = 0
        while (i < 3 && running && !sentOk) {
            val sendBtn = until(if (i == 0) 10000L else 4000L, 150) { getSend(it) }
            if (sendBtn == null) { sentOk = proofDone(b.snap()); break }
            status("capture · envoi « " + sendBtn.label.take(30) + " »")
            b.click(sendBtn)
            val ok = until(15000, 200) { x ->
                val alive = try { sendBtn.node.refresh() } catch (_: Exception) { false }
                if (proofDone(x) || !alive || !sendBtn.node.isEnabled || findNext(x) != null || (findZone(x) == null && findSendBtn(x) == null)) true else null
            }
            sentOk = ok == true
            i++
        }
        if (!sentOk) failProof("preuve non envoyée")
        job.proofSent = true
        proof.clear()
        status("capture envoyée ✔")
        sleep(300)
    }

    private fun stValidate(job: Job) {
        val mm = panelMismatch(job)
        if (mm != null) { status("validation d'une autre tâche → reprise de la bonne tâche"); proof.clear(); fail("RESUME:$mm") }
        // preuve déjà envoyée par l'étape « upload » : on confirme seulement, sans jamais échouer ni annuler
        if (job.proofSent) {
            val v = until(5000, 150) { s -> if (proofDone(s)) "done" else if (findVerifyBtn(s)?.enabled == true) "verify" else null }
            if (v == "verify" && !proofDone(b.snap())) { b.click(findVerifyBtn(b.snap())); sleep(600) }
            return
        }
        var s = b.snap()
        if ((findZone(s) != null || findAddBtn(s) != null) && proof.waitShot(2500) != null) { stUpload(job); return }   // la tâche demande finalement une preuve
        var attempts = 0
        while (running && attempts < 8) {
            attempts++
            val btn = until(10000, 250) { x -> findVerifyBtn(x) ?: findBtn(x, Cfg.VALIDATE) ?: findSendBtn(x) }
            if (btn == null) {
                s = b.snap()
                if (findNext(s) != null) return
                if (proofDone(s) || Regex("afficher d.autres").containsMatchIn(s.text)) return
                if (onMyTasksPage(s)) { status("retour aux tâches…"); goTasksTab(); return }
                fail("bouton Vérifier / Valider introuvable")
            }
            if (!btn.enabled) until(6000, 150) { _ -> val ok = try { btn.node.refresh(); btn.node.isEnabled } catch (_: Exception) { true }; if (ok) true else null }
            status(job.platform + " · clic sur « " + btn.label.take(30) + " »")
            b.click(btn)
            sleep(500)
            val alive = try { btn.node.refresh() } catch (_: Exception) { false }
            if (alive && !proofDone(b.snap())) { b.clickFast(btn) }        // 2e méthode si le 1er clic n'a rien déclenché
            sleep(600)
            s = b.snap()
            if (Regex("service de verification est occupe|veuillez reessayer|verification est occupe").containsMatchIn(s.text)) {
                status("vérif. occupée – essai $attempts"); sleep(2500L + attempts * 500L); continue
            }
            if (findNext(s) != null || proofDone(s) || Regex("tache suivante|afficher d.autres").containsMatchIn(s.text)) { status("vérification envoyée ✔"); return }
            if (findVerifyBtn(s) != null || findBtn(s, Cfg.VALIDATE) != null) { status("re-clic Vérifier ($attempts)"); sleep(700); continue }
            sleep(500)
        }
        if (findNext(b.snap()) != null) return
        fail("validation non confirmée")
    }

    private val labelOf = mapOf("open" to "ouverture de la tâche", "start" to "Commencer", "copy" to "copie du commentaire", "link" to "ouvre le lien",
        "wait" to "action sociale…", "broken" to "lien cassé", "keep" to "garder la tâche", "upload" to "envoi capture", "validate" to "Vérifier / Valider")

    fun runJob(job: Job): Boolean {
        // RÈGLE : jamais de tâche « J'aime » sur TikTok
        if (job.platform == "tiktok" && job.kind == "like") fail("like TikTok ignoré (jamais traité)")
        val flow = Cfg.flow(job.platform, job.kind)
        while (running && job.stage < flow.size) {
            val s = b.snap()
            if (placesTaken(s) || verifPending(s)) { recoverFromBlockedScreen(); fail("écran bloqué – tâche suivante") }
            val name = flow[job.stage]
            // RÈGLE : une tâche d'un réseau n'est jamais poursuivie sur un autre réseau
            if (job.stage >= 2) {
                val pi = readPanelTask(s)
                if (pi != null && pi.platform == "tiktok" && pi.kind == "like") { status("like TikTok ignoré → tâche annulée"); cancelCurrentTask(); fail("like TikTok ignoré (jamais traité)") }
                if (pi != null && pi.platform != job.platform) {
                    sleep(350)
                    val pi2 = readPanelTask(b.snap())
                    if (pi2 != null && pi2.platform != job.platform) {
                        status("réseau différent : tâche " + job.platform + " ≠ panneau " + pi2.platform + " → annulation de la tâche affichée")
                        if (cancelCurrentTask()) { unmarkAttempted(job.id); fail("CANCELOLD:tâche précédente annulée (" + pi2.platform + ")") }
                        fail("RESUME:réseau différent (" + job.platform + " / " + pi2.platform + ")")
                    }
                }
            }
            status(lab(job.platform) + " · " + labelOf[name])
            when (name) {
                "open" -> stOpen(job); "start" -> stStart(job); "copy" -> stCopy(job); "link" -> stLink(job); "wait" -> stWait(job)
                "broken" -> stBroken(); "keep" -> stKeep(); "upload" -> stUpload(job); "validate" -> stValidate(job)
            }
            job.stage++
            if (job.stage < flow.size && name != "open") pause()
        }
        if (!running || job.stage < flow.size) return false

        Prefs.addDone(ctx, job.platform, job.price)
        if (job.link != null) Prefs.markLink(ctx, job.link!!)
        // l'identifiant d'une carte « commentaire » est souvent identique d'une tâche à l'autre : on le libère après 8 s
        attempted[job.id] = now() - Cfg.ATTEMPT_TTL + 8000
        status("tâche envoyée en vérification ✔ · +$" + String.format(Locale.US, "%.4f", job.price))
        updateBalance(b.snap())
        val next = findNext(b.snap())
        if (next != null) { sleep(60); b.click(next); sleep(150) }
        if (job.viaMy || onMyTasksPage(b.snap())) { status("retour onglet Tâches…"); goTasksTab() }
        tabsTried.clear()
        return true
    }

    // ---------------------------------------------------------------- boucle principale
    private var lastFound = 0L
    private var blockedClicks = 0
    private var notBrowserSince = 0L
    private var ytRetryN = 0
    private var ytRetryTs = 0L

    fun run() {
        lastFound = now()
        status("en cours · recherche de tâches…")
        while (running) {
            try { loopRaw() }
            catch (e: Exception) {
                status("⚠ incident : " + (e.message ?: e.javaClass.simpleName).take(80) + " → reprise automatique")
                proof.clear(); sleep(800)
            }
            if (running) sleep(200)
        }
    }

    private fun checkOffline() {
        if (b.online()) return
        sleep(3000)
        while (running && !b.online()) { status("connexion Internet perdue – attente du retour…"); sleep(2000) }      // jamais d'arrêt : on attend le retour d'Internet
    }

    /** le navigateur doit être au premier plan et sur pr.social */
    private fun ensureOnPr(s: Snap): Boolean {
        if (s.pkg !in BotService.BROWSERS) {
            if (s.pkg == b.packageName || s.pkg.isEmpty()) {
                if (notBrowserSince == 0L) notBrowserSince = now()
                status("ouvrez pr.social dans le navigateur…")
                if (now() - notBrowserSince > 6000) { b.openUrl(Cfg.LIST_URL); notBrowserSince = now() + 6000 }
            } else {
                if (s.pkg in Cfg.APP_PKGS) { b.back(); sleep(800) }
                else { if (notBrowserSince == 0L) notBrowserSince = now(); if (now() - notBrowserSince > 15000) { b.openUrl(Cfg.LIST_URL); notBrowserSince = now() } }
            }
            sleep(1200)
            return false
        }
        notBrowserSince = 0L
        if (s.url.isNotEmpty() && !s.url.contains("pr.social")) {
            if (isSocialPage(s, null)) { b.back(); sleep(900) }
            else { status("retour sur pr.social…"); b.openUrl(Cfg.LIST_URL); sleep(3000) }
            return false
        }
        return true
    }

    private fun loopRaw() {
        val dur = Prefs.durMin(ctx) * 60000L
        val st = Prefs.startedAt(ctx)
        if (st > 0 && now() - st >= dur) { Prefs.setFirstStart(ctx, 0L); b.stopBot(true, "durée atteinte"); return }
        checkOffline()
        var s = b.snap()
        if (!ensureOnPr(s)) return
        scanLimits(s)
        updateHud(s)

        if (verifPending(s)) { waitForVerification(); return }
        // places prises, ou écran SANS tâche avec un bouton « suivant »
        if (placesTaken(s) || (findNext(s) != null && collect(s).isEmpty())) {
            if (++blockedClicks <= 3) { if (recoverFromBlockedScreen()) { sleep(120); return } }
        } else blockedClicks = 0
        // une tâche est déjà en cours (barre « Il y a une tâche en cours ») : on la TERMINE avant d'en commencer une autre
        if (findProgressBar(s) != null) {
            status("tâche en cours détectée → on la termine d'abord")
            if (resumeLostTask(true)) return
            if (resumeCount < 6 && now() - lastResume < 4000) { sleep(600); return }
        }
        if (resumeLostTask()) return
        for (p in NETS) checkPlatformPause(p)
        if (freePlatforms(b.snap()).isEmpty()) { waitForUnlimited(); tabsTried.clear(); return }

        status("recherche rapide…")
        val pick = sweepForTask()
        if (pick == null) {
            val paused = NETS.filter { isLimited(it) }.map { lab(it) + " " + fmtTime(limitLeftMs(it) / 1000) }
            status(if (paused.isNotEmpty()) "aucune tâche libre (en pause : " + paused.joinToString(", ") + ")" else "à l'affût… (balayage Tous / YouTube / TikTok / Instagram)")
            if (now() - lastFound > Cfg.RELOAD_IDLE_MS) { lastFound = now(); recoverToList() }       // longtemps rien : on recharge la page
            sleep(30)
            return
        }
        lastFound = now()
        lastDonePlat = pick.platform
        picked = pick.nd; pickedId = pick.id
        val job = Job(pick.id, pick.platform, pick.kind, pick.price, pick.handle)
        markAttempted(job.id)
        status("sélection · " + lab(pick.platform) + " · $" + String.format(Locale.US, "%.4f", pick.price) + " (meilleur prix)")
        try {
            val finished = runJob(job)
            if (finished) checkPlatformPause(job.platform)
        } catch (e: JobFail) { handleFailure(job, e) }
        sleep(20)
    }

    private fun handleFailure(job: Job, e: JobFail) {
        val m = e.message ?: ""
        status("échec : $m → nouvelle tâche")

        // tâche précédente (différente) annulée : on relance aussitôt la recherche
        if (m.startsWith("CANCELOLD:")) { try { if (onMyTasksPage(b.snap())) goTasksTab() } catch (_: Exception) {}; tabsTried.clear(); sleep(120); return }

        // une autre tâche était en cours côté site : on l'a ouverte, on la termine (action + capture + envoi)
        if (m.startsWith("RESUME:")) {
            unmarkAttempted(job.id)
            var ok = false
            try { ok = resumeLostTask(false, true) } catch (x: JobFail) { status("reprise KO : " + x.message) }
            if (!ok) { status("tâche en cours non reprise → retour liste"); goTasksTab(); sleep(3000) }
            sleep(200); return
        }

        // souci de capture / d'envoi de preuve : la tâche est GARDÉE (aucune annulation), retour à la liste
        if (m.startsWith("PROOF:")) {
            status("capture : " + m.substring(6) + " → tâche gardée, suivante")
            proof.clear()
            if (findNext(b.snap()) != null) clickNextTask("capture KO (tâche gardée)") else recoverToList()
            sleep(200); return
        }

        // vérif. en cours → attendre comme demandé par le site
        if (verifPending(b.snap())) { waitForVerification(); return }

        // places prises → clic immédiat « Tâche suivante »
        if (placesTaken(b.snap()) || Regex("places prises", RegexOption.IGNORE_CASE).containsMatchIn(m)) {
            if (clickNextTask("places prises")) { sleep(250); return }
        }

        // compte réseau en pause (chronomètre) → tâche suivante d'un autre réseau
        if (m.contains("en pause")) {
            if (findNext(b.snap()) != null) clickNextTask("compte en pause") else cancelCurrentTask()
            tabsTried.clear(); sleep(250); return
        }

        val msg = m.lowercase()
        val unavailable = Regex("introuvable|not found|n'existe|unavailable|private|supprim|compte.*exist|video.*exist|page isn't available|user not found|doesn't exist|inexistant|texte introuvable|bouton.*introuvable|pas de bouton|no button|link.*weird|lien.*bizarre").containsMatchIn(msg)

        // YouTube : bouton J'aime / S'abonner non trouvé (page lente, bandeau cookies…) → on NE annule PAS : 2 nouveaux essais
        if (job.platform == "youtube" && msg.contains("bouton") && !Regex("vid[eé]o introuvable").containsMatchIn(msg)) {
            if (now() - ytRetryTs > 15 * 60000) ytRetryN = 0
            if (ytRetryN < 2) {
                ytRetryN++; ytRetryTs = now()
                status("YouTube : bouton non trouvé → nouvel essai $ytRetryN/2 (tâche gardée)")
                sleep(600); return
            }
        }

        // lien / onglet perdu : si une capture est dispo, tenter de terminer via Mes tâches au lieu d'abandonner
        if (Regex("lien |onglet |delai |délai |capture manquante").containsMatchIn(msg) && !unavailable) {
            if (proof.shot != null && pageLooksLikeActiveTask(b.snap())) {
                try {
                    status("récupération Mes tâches (capture dispo)…")
                    job.viaMy = true
                    val flow = Cfg.flow(job.platform, job.kind)
                    val up = flow.indexOf("upload")
                    job.stage = if (up >= 0) up else Math.max(0, flow.indexOf("validate"))
                    if (runJob(job)) { checkPlatformPause(job.platform); return }
                } catch (e2: JobFail) { status("récup Mes tâches échouée : " + e2.message) }
            }
        }
        if (unavailable || Regex("lien |onglet |delai |délai ").containsMatchIn(msg)) {
            cancelCurrentTask()
            try { if (onMyTasksPage(b.snap())) goTasksTab() } catch (_: Exception) {}       // retour à l'onglet « Tâches » pour chercher une nouvelle tâche
            ensureOnPr(b.snap())
            sleep(600); return
        }

        // sinon : essayer « Tâche suivante » / « Afficher d'autres tâches »
        if (findNext(b.snap()) != null) { clickNextTask("récupération"); sleep(250); return }

        // annuler par défaut
        cancelCurrentTask()
        if (!ensureOnPr(b.snap())) return
        if (collect(b.snap()).isEmpty()) recoverToList() else sleep(700)
    }
}
