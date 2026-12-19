package com.taskbot.pr

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Écran de réglages du bot (limite, pause, durée) + démarrage */
class MainActivity : Activity() {
    private val limEdits = HashMap<String, EditText>()
    private val pauEdits = HashMap<String, EditText>()
    private val checks = HashMap<String, CheckBox>()
    private lateinit var durEdit: EditText
    private lateinit var info: TextView
    private lateinit var counters: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun num(e: EditText, def: Int): Int = e.text.toString().trim().toIntOrNull() ?: def

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(24), dp(16), dp(24))
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        val title = TextView(this)
        title.text = "🤖 Task Bot PR Social"
        title.textSize = 22f
        root.addView(title)

        info = TextView(this)
        info.setPadding(0, dp(8), 0, dp(8))
        root.addView(info)

        val bAcc = Button(this)
        bAcc.text = "1) Activer le service d'accessibilité"
        bAcc.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        root.addView(bAcc)

        val h = TextView(this)
        h.text = "2) Réglages"
        h.textSize = 18f
        h.setPadding(0, dp(12), 0, dp(4))
        root.addView(h)

        val rowDur = LinearLayout(this)
        rowDur.orientation = LinearLayout.HORIZONTAL
        rowDur.gravity = Gravity.CENTER_VERTICAL
        val tDur = TextView(this); tDur.text = "Durée max (min) : "
        durEdit = EditText(this)
        durEdit.inputType = InputType.TYPE_CLASS_NUMBER
        durEdit.setText(Prefs.durMin(this).toString())
        rowDur.addView(tDur); rowDur.addView(durEdit, LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(rowDur)

        val hdr = TextView(this)
        hdr.text = "Réseau  •  Limite de tâches (0 = illimité)  •  Pause (min)"
        hdr.setPadding(0, dp(8), 0, dp(2))
        root.addView(hdr)

        for (p in NETS) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            val cb = CheckBox(this)
            cb.text = NET_LABEL[p]
            cb.isChecked = Prefs.enabled(this, p)
            val le = EditText(this); le.inputType = InputType.TYPE_CLASS_NUMBER; le.setText(Prefs.limit(this, p).toString())
            val pe = EditText(this); pe.inputType = InputType.TYPE_CLASS_NUMBER; pe.setText(Prefs.pause(this, p).toString())
            row.addView(cb, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(le, LinearLayout.LayoutParams(dp(80), LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(pe, LinearLayout.LayoutParams(dp(80), LinearLayout.LayoutParams.WRAP_CONTENT))
            root.addView(row)
            checks[p] = cb; limEdits[p] = le; pauEdits[p] = pe
        }

        val bSave = Button(this)
        bSave.text = "Enregistrer les réglages"
        bSave.setOnClickListener { save(); Toast.makeText(this, "Réglages enregistrés", Toast.LENGTH_SHORT).show() }
        root.addView(bSave)

        val h3 = TextView(this)
        h3.text = "3) Lancer"
        h3.textSize = 18f
        h3.setPadding(0, dp(12), 0, dp(4))
        root.addView(h3)

        val bStart = Button(this)
        bStart.text = "▶ Démarrer et ouvrir pr.social dans Chrome"
        bStart.setOnClickListener {
            save()
            val svc = BotService.instance
            if (svc == null) {
                Toast.makeText(this, "Activez d'abord le service d'accessibilité (bouton 1)", Toast.LENGTH_LONG).show()
            } else {
                svc.startBot()
                openPr()
            }
        }
        root.addView(bStart)

        val bStop = Button(this)
        bStop.text = "■ Stop"
        bStop.setOnClickListener { BotService.instance?.stopBot(true) }
        root.addView(bStop)

        val bReset = Button(this)
        bReset.text = "↺ Remettre les compteurs à zéro"
        bReset.setOnClickListener { Prefs.resetCounters(this); refresh() }
        root.addView(bReset)

        counters = TextView(this)
        counters.setPadding(0, dp(12), 0, 0)
        root.addView(counters)

        val help = TextView(this)
        help.setTextColor(Color.DKGRAY)
        help.setPadding(0, dp(16), 0, 0)
        help.text = "Astuce : dans Réglages Android → Applications → Instagram / TikTok / YouTube → « Ouvrir par défaut », " +
            "désactivez « Ouvrir les liens pris en charge », sinon les liens s'ouvrent dans l'application et non dans Chrome. " +
            "Connectez-vous une fois à chaque réseau dans Chrome."
        root.addView(help)
    }

    private fun openPr() {
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://pr.social/tasks"))
        i.setPackage("com.android.chrome")
        try { startActivity(i) } catch (e: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://pr.social/tasks")))
        }
    }

    private fun save() {
        Prefs.setDurMin(this, num(durEdit, 1440).coerceAtLeast(1))
        for (p in NETS) {
            Prefs.setEnabled(this, p, checks[p]!!.isChecked)
            Prefs.setLimit(this, p, num(limEdits[p]!!, 0).coerceAtLeast(0))
            Prefs.setPause(this, p, num(pauEdits[p]!!, 15).coerceAtLeast(1))
        }
    }

    private fun refresh() {
        val on = BotService.instance != null
        info.text = (if (on) "✅ Service d'accessibilité actif" else "⚠ Service d'accessibilité NON actif") +
            "\nStatut : " + Prefs.lastStatus(this)
        val sb = StringBuilder("Tâches finies :\n")
        var tot = 0
        for (p in NETS) { val t = Prefs.total(this, p); tot += t; sb.append(NET_LABEL[p]).append(" : ").append(t).append("   (lot ").append(Prefs.lot(this, p)).append(")\n") }
        sb.append("Total : ").append(tot)
        counters.text = sb.toString()
    }

    private val tick = object : Runnable {
        override fun run() { refresh(); info.postDelayed(this, 1500) }
    }

    override fun onResume() { super.onResume(); tick.run() }
    override fun onPause() { super.onPause(); info.removeCallbacks(tick) }
}
