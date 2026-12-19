package com.taskbot.pr

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView

/** Fenêtre flottante du bot (équivalent du panneau « 🤖 Task Bot » de l'extension) : réseaux, limites, Démarrer / Stop, statut, statistiques. */
class Panel(private val svc: BotService) {
    private val wm = svc.getSystemService(android.content.Context.WINDOW_SERVICE) as WindowManager
    private lateinit var root: LinearLayout
    private lateinit var body: LinearLayout
    private lateinit var lp: WindowManager.LayoutParams
    private var shown = false
    private var hidden = false

    private lateinit var badge: TextView
    private lateinit var toggle: TextView
    private lateinit var statusTv: TextView
    private lateinit var tabsTv: TextView
    private lateinit var tTime: TextView
    private lateinit var tDone: TextView
    private lateinit var tBal: TextView
    private lateinit var tGain: TextView
    private lateinit var startBtn: Button
    private val cbs = HashMap<String, CheckBox>()
    private val lots = HashMap<String, TextView>()
    private val lims = HashMap<String, TextView>()
    private val fins = HashMap<String, TextView>()

    private fun dp(v: Int) = svc.dp(v)
    private fun tv(text: String, size: Float = 12f, color: Int = Color.rgb(232, 232, 239)): TextView {
        val t = TextView(svc); t.text = text; t.textSize = size; t.setTextColor(color); return t
    }
    private fun smallBtn(text: String, w: Int = 30): Button {
        val b = Button(svc)
        b.text = text; b.textSize = 14f; b.minWidth = 0; b.minimumWidth = 0; b.minHeight = 0; b.minimumHeight = 0
        b.setPadding(0, 0, 0, 0); b.isAllCaps = false
        b.layoutParams = LinearLayout.LayoutParams(dp(w), dp(30))
        return b
    }

    fun build() {
        root = LinearLayout(svc)
        root.orientation = LinearLayout.VERTICAL
        val bg = GradientDrawable(); bg.setColor(Color.argb(238, 18, 18, 26)); bg.cornerRadius = dp(12).toFloat()
        root.background = bg
        root.setPadding(dp(10), dp(8), dp(10), dp(8))

        // ----- en-tête (glisser pour déplacer) -----
        val head = LinearLayout(svc); head.orientation = LinearLayout.HORIZONTAL; head.gravity = Gravity.CENTER_VERTICAL
        val title = tv("🤖 Task Bot", 14f, Color.WHITE); title.setTypeface(null, android.graphics.Typeface.BOLD)
        badge = tv("arrêté", 11f, Color.rgb(160, 160, 184)); badge.setPadding(dp(8), dp(1), dp(8), dp(1))
        toggle = tv("▾", 18f, Color.WHITE); toggle.setPadding(dp(14), 0, dp(4), 0)
        head.addView(title); head.addView(badge, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = dp(8) })
        head.addView(View(svc), LinearLayout.LayoutParams(0, 1, 1f)); head.addView(toggle)
        root.addView(head)

        // ----- corps -----
        body = LinearLayout(svc); body.orientation = LinearLayout.VERTICAL
        val hdr = LinearLayout(svc); hdr.orientation = LinearLayout.HORIZONTAL
        hdr.addView(tv("Réseau", 11f, Color.rgb(150, 150, 170)), LinearLayout.LayoutParams(0, -2, 1f))
        hdr.addView(tv("Lot", 11f, Color.rgb(150, 150, 170)), LinearLayout.LayoutParams(dp(52), -2))
        hdr.addView(tv("Limite", 11f, Color.rgb(150, 150, 170)), LinearLayout.LayoutParams(dp(98), -2))
        hdr.addView(tv("Finies", 11f, Color.rgb(150, 150, 170)), LinearLayout.LayoutParams(dp(40), -2))
        body.addView(hdr)
        for (p in NETS) {
            val row = LinearLayout(svc); row.orientation = LinearLayout.HORIZONTAL; row.gravity = Gravity.CENTER_VERTICAL
            val cb = CheckBox(svc); cb.text = NET_LABEL[p]; cb.textSize = 12f; cb.setTextColor(Color.WHITE)
            cb.isChecked = Prefs.enabled(svc, p)
            cb.setOnClickListener {
                Prefs.setEnabled(svc, p, cb.isChecked)
                Prefs.setAutoOff(svc, p, false)
                Prefs.setUserOff(svc, p, !cb.isChecked)      // décoché à la main = choix de l'utilisateur, jamais réactivé par le bot
            }
            val lot = tv("0/∞", 12f); lot.gravity = Gravity.CENTER
            val minus = smallBtn("−"); val plus = smallBtn("+")
            val lim = tv("0", 13f, Color.WHITE); lim.gravity = Gravity.CENTER
            minus.setOnClickListener { Prefs.setLimit(svc, p, (Prefs.limit(svc, p) - 1).coerceAtLeast(0)); refresh() }
            plus.setOnClickListener { Prefs.setLimit(svc, p, Prefs.limit(svc, p) + 1); refresh() }
            minus.setOnLongClickListener { Prefs.setLimit(svc, p, (Prefs.limit(svc, p) - 10).coerceAtLeast(0)); refresh(); true }
            plus.setOnLongClickListener { Prefs.setLimit(svc, p, Prefs.limit(svc, p) + 10); refresh(); true }
            val fin = tv("0", 13f, Color.WHITE); fin.gravity = Gravity.CENTER; fin.setTypeface(null, android.graphics.Typeface.BOLD)
            row.addView(cb, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(lot, LinearLayout.LayoutParams(dp(52), -2))
            row.addView(minus); row.addView(lim, LinearLayout.LayoutParams(dp(38), -2)); row.addView(plus)
            row.addView(fin, LinearLayout.LayoutParams(dp(40), -2))
            body.addView(row)
            cbs[p] = cb; lots[p] = lot; lims[p] = lim; fins[p] = fin
        }

        val acts = LinearLayout(svc); acts.orientation = LinearLayout.HORIZONTAL
        startBtn = Button(svc); startBtn.textSize = 13f; startBtn.isAllCaps = false
        val stopBtn = Button(svc); stopBtn.text = "■ Stop"; stopBtn.textSize = 13f; stopBtn.isAllCaps = false
        val resetBtn = Button(svc); resetBtn.text = "↺"; resetBtn.textSize = 13f; resetBtn.isAllCaps = false
        startBtn.setOnClickListener { svc.startBot(false) }
        stopBtn.setOnClickListener { svc.stopBot(true) }
        resetBtn.setOnClickListener { Thread { svc.resetCounters() }.start() }
        acts.addView(startBtn, LinearLayout.LayoutParams(0, dp(42), 1.3f))
        acts.addView(stopBtn, LinearLayout.LayoutParams(0, dp(42), 1f))
        acts.addView(resetBtn, LinearLayout.LayoutParams(dp(52), dp(42)))
        body.addView(acts, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(4) })

        val stBox = LinearLayout(svc); stBox.orientation = LinearLayout.VERTICAL
        val sbg = GradientDrawable(); sbg.setColor(Color.argb(255, 30, 30, 44)); sbg.cornerRadius = dp(8).toFloat()
        stBox.background = sbg; stBox.setPadding(dp(8), dp(4), dp(8), dp(4))
        stBox.addView(tv("Statut en cours", 10f, Color.rgb(150, 150, 170)))
        statusTv = tv(Prefs.lastStatus(svc), 12f, Color.rgb(255, 190, 60))
        stBox.addView(statusTv)
        body.addView(stBox, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(6) })

        tabsTv = tv("Onglets : …", 10f, Color.rgb(150, 150, 170))
        body.addView(tabsTv, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(4) })

        val stats = LinearLayout(svc); stats.orientation = LinearLayout.HORIZONTAL
        fun stat(label: String): TextView {
            val c = LinearLayout(svc); c.orientation = LinearLayout.VERTICAL; c.gravity = Gravity.CENTER
            c.addView(tv(label, 9f, Color.rgb(150, 150, 170)))
            val v = tv("0", 13f, Color.WHITE); v.setTypeface(null, android.graphics.Typeface.BOLD); c.addView(v)
            stats.addView(c, LinearLayout.LayoutParams(0, -2, 1f)); return v
        }
        tTime = stat("Temps actif"); tDone = stat("Tâches finies"); tBal = stat("Solde"); tGain = stat("Gagné")
        body.addView(stats, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(6) })
        body.addView(tv("PR Social · multi-réseaux · Android v1.0", 9f, Color.rgb(110, 110, 130)), LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(4) })
        root.addView(body)

        lp = WindowManager.LayoutParams(dp(312), WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = dp(6); lp.y = dp(70)

        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        head.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.abs(e.rawX - sx) + Math.abs(e.rawY - sy) > dp(6)) moved = true
                    if (moved) { lp.x = ox + (e.rawX - sx).toInt(); lp.y = oy + (e.rawY - sy).toInt(); try { wm.updateViewLayout(root, lp) } catch (_: Exception) {} }
                }
                MotionEvent.ACTION_UP -> if (!moved) setCollapsed(body.visibility == View.VISIBLE)
            }
            true
        }
        setCollapsed(Prefs.panelCollapsed(svc), false)
        refresh()
    }

    private fun setCollapsed(c: Boolean, save: Boolean = true) {
        body.visibility = if (c) View.GONE else View.VISIBLE
        toggle.text = if (c) "▸" else "▾"
        if (save) Prefs.setPanelCollapsed(svc, c)
        if (shown) try { wm.updateViewLayout(root, lp) } catch (_: Exception) {}
    }

    fun show() { if (shown) return; try { wm.addView(root, lp); shown = true; root.visibility = if (hidden) View.INVISIBLE else View.VISIBLE } catch (_: Exception) {} }
    fun hide() { if (!shown) return; try { wm.removeView(root) } catch (_: Exception) {}; shown = false }

    /** masque la fenêtre sans la retirer (pendant une capture d'écran ou un appui sous la fenêtre) */
    fun setHidden(h: Boolean) {
        hidden = h
        val l = java.util.concurrent.CountDownLatch(1)
        svc.ui.post { try { root.visibility = if (h) View.INVISIBLE else View.VISIBLE } catch (_: Exception) {}; l.countDown() }
        try { l.await(500, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) {}
    }

    fun contains(x: Int, y: Int): Boolean {
        if (!shown || hidden) return false
        val loc = IntArray(2); root.getLocationOnScreen(loc)
        return x >= loc[0] && x <= loc[0] + root.width && y >= loc[1] && y <= loc[1] + root.height
    }

    fun setStatus(s: String) {
        if (!::statusTv.isInitialized) return
        statusTv.text = s
        updateBadge(s)
    }

    private fun updateBadge(s: String) {
        val bg = GradientDrawable(); bg.cornerRadius = dp(10).toFloat()
        val paused = svc.isRunning && NETS.any { Prefs.pauseUntil(svc, it) > System.currentTimeMillis() } && Regex("pause").containsMatchIn(s)
        when {
            !svc.isRunning -> { badge.text = "arrêté"; badge.setTextColor(Color.rgb(160, 160, 184)); bg.setColor(Color.rgb(42, 42, 58)) }
            paused -> { badge.text = "pause"; badge.setTextColor(Color.rgb(255, 190, 60)); bg.setColor(Color.rgb(70, 52, 20)) }
            else -> { badge.text = "en cours"; badge.setTextColor(Color.rgb(90, 220, 130)); bg.setColor(Color.rgb(20, 60, 36)) }
        }
        badge.background = bg
        startBtn.text = if (svc.isRunning) "▶ En cours…" else "▶ Démarrer"
        startBtn.isEnabled = !svc.isRunning
    }

    private fun fmt(sec: Long): String = String.format("%02d:%02d", sec / 60, sec % 60)

    /** appelé chaque seconde (fil principal) */
    fun refresh() {
        if (!::root.isInitialized) return
        val now = System.currentTimeMillis()
        for (p in NETS) {
            val left = Prefs.pauseUntil(svc, p) - now
            val lim = Prefs.limit(svc, p)
            if (left > 0) { lots[p]!!.text = "⏸ " + fmt((left + 999) / 1000); lots[p]!!.setTextColor(Color.rgb(255, 190, 60)) }
            else { lots[p]!!.text = Prefs.lot(svc, p).toString() + "/" + (if (lim > 0) lim.toString() else "∞"); lots[p]!!.setTextColor(Color.rgb(232, 232, 239)) }
            lims[p]!!.text = lim.toString()
            fins[p]!!.text = Prefs.total(svc, p).toString()
            if (cbs[p]!!.isChecked != Prefs.enabled(svc, p)) cbs[p]!!.isChecked = Prefs.enabled(svc, p)
        }
        tDone.text = Prefs.doneAll(svc).toString()
        tBal.text = if (svc.hudBalance == "?") "?" else "$" + svc.hudBalance
        tGain.text = "$" + svc.hudGain
        tabsTv.text = svc.hudTabs
        val st = Prefs.startedAt(svc)
        tTime.text = if (svc.isRunning && st > 0) { val s = (now - st) / 1000; String.format("%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) } else "00:00"
        updateBadge(statusTv.text.toString())
    }
}
