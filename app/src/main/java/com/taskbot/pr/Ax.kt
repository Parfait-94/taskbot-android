package com.taskbot.pr

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.text.Normalizer

/** Outils de texte + « instantané » de l'écran (un seul parcours de l'arbre d'accessibilité, ensuite tout est lu en mémoire). */
object Ax {
    private val marks = Regex("\\p{M}+")
    private val spaces = Regex("\\s+")

    fun norm(s: String?): String {
        if (s == null || s.isEmpty()) return ""
        val t = Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "")
        return t.lowercase().replace('\u2019', '\'').replace('\u2018', '\'').replace('`', '\'').replace(spaces, " ").trim()
    }

    const val SUB_CAP = 2500
    private const val MAX_NODES = 6000
    private const val URL_KEY = "AccessibilityNodeInfo.targetUrl"
    private val URL_IDS = listOf("url_bar", "mozac_browser_toolbar_url_view", "location_bar_edit_text", "url_field", "search_box_text")

    fun snapshot(root: AccessibilityNodeInfo?, sw: Int, sh: Int): Snap {
        val list = ArrayList<Nd>(600)
        if (root == null) return Snap("", list, sw, sh)
        val pkg = root.packageName?.toString() ?: ""
        val stack = ArrayList<Nd>(64)
        val rootNd = Nd(root, null, 0)
        stack.add(rootNd)
        while (stack.isNotEmpty() && list.size < MAX_NODES) {
            val n = stack.removeAt(stack.size - 1)
            n.fill()
            list.add(n)
            n.parent?.kids?.add(n)
            if (n.depth < 80) {
                val cnt = try { n.node.childCount } catch (_: Exception) { 0 }
                for (i in cnt - 1 downTo 0) {
                    val c = try { n.node.getChild(i) } catch (_: Exception) { null } ?: continue
                    stack.add(Nd(c, n, n.depth + 1))
                }
            }
        }
        // texte de tout le sous-arbre (des feuilles vers la racine). Chrome duplique souvent le texte d'un parent et de ses enfants :
        // on ne garde qu'une copie (« instagram 59 » + enfants « instagram », « 59 » = « instagram 59 »).
        for (i in list.indices.reversed()) {
            val n = list[i]
            val own = n.label
            var tooLong = own.length > SUB_CAP
            val kb = StringBuilder()
            if (!tooLong) for (k in n.kids) {
                val ks = k.sub
                if (ks == null) { tooLong = true; break }
                if (ks.isNotEmpty()) {
                    if (kb.isNotEmpty()) kb.append(' ')
                    kb.append(ks)
                    if (kb.length > SUB_CAP) { tooLong = true; break }
                }
            }
            if (tooLong) { n.sub = null; continue }
            val kt = kb.toString()
            n.sub = when {
                own.isEmpty() -> kt
                kt.isEmpty() -> own
                own.contains(kt) -> own
                kt.contains(own) -> kt
                else -> "$own $kt"
            }
            if (n.sub!!.length > SUB_CAP) n.sub = null
        }
        val s = Snap(pkg, list, sw, sh)
        s.url = findUrl(list)
        return s
    }

    private fun findUrl(list: List<Nd>): String {
        for (id in URL_IDS) {
            val n = list.firstOrNull { it.vid.endsWith(":id/$id") || it.vid.endsWith("/$id") } ?: continue
            val t = Ax.norm(n.node.text?.toString())
            if (t.isNotEmpty()) return t
        }
        return ""
    }
}

class Nd(val node: AccessibilityNodeInfo, val parent: Nd?, val depth: Int) {
    val rect = Rect()
    var lt = ""            // texte (normalisé)
    var ld = ""            // description (normalisée)
    var label = ""         // texte + description sans doublon
    var href = ""          // adresse d'un lien (fournie par Chrome)
    var raw = ""           // texte d'origine (casse conservée : nécessaire pour les adresses)
    var clickable = false
    var enabled = true
    var checked = false
    var editable = false
    var scrollable = false
    var cls = ""
    var vid = ""
    var sub: String? = null
    val kids = ArrayList<Nd>(3)

    fun fill() {
        try { node.getBoundsInScreen(rect) } catch (_: Exception) {}
        val t = node.text?.toString() ?: ""
        val d = node.contentDescription?.toString() ?: ""
        lt = Ax.norm(t); ld = Ax.norm(d)
        raw = if (t.isEmpty()) d else if (d.isEmpty() || d == t) t else "$t $d"
        var h = ""
        if (lt.isEmpty() && ld.isEmpty()) { h = Ax.norm(try { node.hintText?.toString() } catch (_: Exception) { null }) }
        label = when {
            lt.isEmpty() -> if (ld.isNotEmpty()) ld else h
            ld.isEmpty() || ld == lt -> lt
            lt.contains(ld) -> lt
            ld.contains(lt) -> ld
            else -> "$lt $ld"
        }
        clickable = node.isClickable
        enabled = node.isEnabled
        checked = node.isChecked || node.isSelected
        editable = node.isEditable
        scrollable = node.isScrollable
        cls = node.className?.toString() ?: ""
        vid = node.viewIdResourceName ?: ""
        if (clickable) {
            try { href = node.extras?.getCharSequence("AccessibilityNodeInfo.targetUrl")?.toString() ?: "" } catch (_: Exception) {}
        }
    }

    val w: Int get() = rect.width()
    val h: Int get() = rect.height()
    fun exact(vararg words: String): Boolean = words.any { it == lt || it == ld || it == label }
    fun clickTarget(): Nd? { var c: Nd? = this; var i = 0; while (c != null && i < 8) { if (c.clickable) return c; c = c.parent; i++ }; return null }
    fun isInside(root: Nd?): Boolean { var c: Nd? = this; while (c != null) { if (c === root) return true; c = c.parent }; return false }
    fun descendants(out: ArrayList<Nd> = ArrayList()): ArrayList<Nd> { for (k in kids) { out.add(k); k.descendants(out) }; return out }
    override fun toString() = "[" + label.take(40) + "]"
}

class Snap(val pkg: String, val all: List<Nd>, val sw: Int, val sh: Int) {
    var url = ""
    val ts = System.currentTimeMillis()
    val empty: Boolean get() = all.isEmpty()

    /** le nœud existe à l'écran (peut être plus bas / plus haut : on le fera défiler) */
    fun present(n: Nd) = n.w > 0 && n.h > 0 && n.rect.right > 0 && n.rect.left < sw

    private var textCache: String? = null
    /** texte de toute la page (normalisé) */
    val text: String get() {
        textCache?.let { return it }
        val sb = StringBuilder(4096)
        for (n in all) if (n.label.isNotEmpty() && present(n)) sb.append(n.label).append(' ')
        return sb.toString().also { textCache = it }
    }

    fun first(p: (Nd) -> Boolean): Nd? { for (n in all) if (present(n) && p(n)) return n; return null }
    fun list(p: (Nd) -> Boolean): List<Nd> = all.filter { present(it) && p(it) }
    fun find(re: Regex, maxLen: Int = 300): Nd? = first { it.label.isNotEmpty() && it.label.length <= maxLen && re.containsMatchIn(it.label) }
    fun exact(vararg words: String): Nd? = first { it.exact(*words) }

    /** nœuds les plus internes dont le texte du sous-arbre correspond (aucun enfant ne correspond) */
    fun leafBySub(re: Regex, maxLen: Int): List<Nd> {
        val hit = HashSet<Nd>()
        for (n in all) { val s = n.sub; if (s != null && s.isNotEmpty() && s.length <= maxLen && present(n) && re.containsMatchIn(s)) hit.add(n) }
        return hit.filter { n -> n.kids.none { it in hit } }
    }
}
