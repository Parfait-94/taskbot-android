package com.taskbot.pr

import android.view.accessibility.AccessibilityNodeInfo
import java.text.Normalizer

/** Outils de lecture de l'écran (arbre d'accessibilité) */
object Ax {
    private val marks = Regex("\\p{M}+")
    private val spaces = Regex("\\s+")

    fun norm(s: String?): String {
        if (s == null) return ""
        val t = Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "")
        return t.lowercase().replace('\u2019', '\'').replace(spaces, " ").trim()
    }

    fun label(n: AccessibilityNodeInfo): String {
        val a = n.text?.toString() ?: ""
        val b = n.contentDescription?.toString() ?: ""
        return norm("$a $b")
    }

    fun walk(n: AccessibilityNodeInfo?, depth: Int, f: (AccessibilityNodeInfo) -> Unit) {
        if (n == null || depth > 70) return
        f(n)
        for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1, f)
    }

    fun all(root: AccessibilityNodeInfo?, pred: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        walk(root, 0) { n -> if (n.isVisibleToUser && pred(n)) out.add(n) }
        return out
    }

    fun first(root: AccessibilityNodeInfo?, pred: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        walk(root, 0) { n -> if (found == null && n.isVisibleToUser && pred(n)) found = n }
        return found
    }

    fun subtreeText(n: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        walk(n, 0) { x -> sb.append(label(x)).append(" | ") }
        return sb.toString()
    }

    fun clickableAncestor(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var c: AccessibilityNodeInfo? = n
        var i = 0
        while (c != null && i < 8) {
            if (c.isClickable) return c
            c = c.parent
            i++
        }
        return null
    }
}
