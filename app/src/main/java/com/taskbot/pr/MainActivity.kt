package com.taskbot.pr

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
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

/** Écran de réglages du bot (durée, réseaux, limite, pause) + démarrage. Tout est aussi modifiable en direct dans la fenêtre flottante. */
class MainActivity : Activity() {
    private val limEdits = HashMap<String, EditText>()
    private val pauEdits = HashMap<String, EditText>()
    private val checks = HashMap<String, CheckBox>()
    private lateinit var durEdit: EditText
    private lateinit var info: TextView
    private lateinit var counters: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun num(e: EditText, def: Int): Int = e.text.toString().trim().toIntOrNull() ?: def
    private fun btn(text: String, onClick: () -> Unit): Button { val b = Button(this); b.text = text; b.isAllCaps = false; b.setOnClickListener { onClick() }; return b }
    private fun head(text: String): TextView { val h = TextView(this); h.text = text; h.textSize = 18f; h.setPadding(0, dp(14), 0, dp(4)); return h }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(24), dp(16), dp(24))
        val scroll = ScrollView(this)
        scroll.addView(root)
        setContentView(scroll)

        val title = TextView(this)
        title.text = "🤖 Task Bot PR Social — Android v1.0"
        title.textSize = 21f
        root.addView(title)
        val sub = TextView(this); sub.text = "Même fonctionnement que l'extension Edge v2.8.20"; sub.setTextColor(Color.DKGRAY); root.addView(sub)

        info = TextView(this)
        info.setPadding(0, dp(8), 0, dp(8))
        root.addView(info)

        root.addView(btn("1) Activer le service d'accessibilité") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        root.addView(btn("Android 13+ : « Autoriser les paramètres restreints »") {
            val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")); startActivity(i)
        })
        root.addView(btn("Batterie : ne pas restreindre l'application") { try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {} })

        root.addView(head("2) Réglages"))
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
        hdr.text = "Réseau (coché = autorisé)  •  Limite de tâches (0 = sans limite)  •  Pause (min)"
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
        root.addView(btn("Enregistrer les réglages") { save(); Toast.makeText(this, "Réglages enregistrés", Toast.LENGTH_SHORT).show() })

        root.addView(head("3) Lancer"))
        root.addView(btn("▶ Démarrer et ouvrir pr.social") {
            save()
            val svc = BotService.instance
            if (svc == null) Toast.makeText(this, "Activez d'abord le service d'accessibilité (bouton 1)", Toast.LENGTH_LONG).show()
            else { svc.startBot(false); openPr() }
        })
        root.addView(btn("■ Stop") { BotService.instance?.stopBot(true) })
        root.addView(btn("↺ Remettre les compteurs à zéro") {
            val svc = BotService.instance
            if (svc != null) Thread { svc.resetCounters() }.start() else Prefs.resetCounters(this, null, null)
            refresh()
        })

        counters = TextView(this)
        counters.setPadding(0, dp(12), 0, 0)
        root.addView(counters)

        val help = TextView(this)
        help.setTextColor(Color.DKGRAY)
        help.setPadding(0, dp(16), 0, 0)
        help.text = "Conseils :\n" +
            "• Dans Chrome : menu ⋮ → « Version pour ordinateur » (coché). La page pr.social a alors la même disposition que sur PC (onglets réseaux à gauche, tâche à droite) : le bot la lit beaucoup mieux.\n" +
            "• Connectez-vous une fois à pr.social, Instagram, TikTok, YouTube, Snapchat dans Chrome.\n" +
            "• Réglages Android → Applications → Instagram / TikTok / YouTube → « Ouvrir par défaut » : désactivez « Ouvrir les liens pris en charge », sinon les liens s'ouvrent dans l'application et non dans Chrome.\n" +
            "• Laissez l'écran allumé et le téléphone branché. Les captures sont dans Galerie > Pictures/TaskBot (supprimées après envoi).\n" +
            "• La fenêtre flottante permet de cocher les réseaux, régler la limite (− / +), Démarrer, Stop et ↺ en direct."
        root.addView(help)
    }

    private fun openPr() {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(Cfg.LIST_URL))
        i.setPackage("com.android.chrome")
        try { startActivity(i) } catch (e: Exception) { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Cfg.LIST_URL))) } catch (_: Exception) {} }
    }

    private fun save() {
        Prefs.setDurMin(this, num(durEdit, 1440).coerceAtLeast(1))
        for (p in NETS) {
            val on = checks[p]!!.isChecked
            if (on != Prefs.enabled(this, p)) { Prefs.setUserOff(this, p, !on); Prefs.setAutoOff(this, p, false) }
            Prefs.setEnabled(this, p, on)
            Prefs.setLimit(this, p, num(limEdits[p]!!, 0).coerceAtLeast(0))
            Prefs.setPause(this, p, num(pauEdits[p]!!, Cfg.DEFAULT_PAUSE_MIN).coerceAtLeast(1))
        }
    }

    private fun refresh() {
        val on = BotService.instance != null
        info.text = (if (on) "✅ Service d'accessibilité actif" else "⚠ Service d'accessibilité NON actif") +
            "\nStatut : " + Prefs.lastStatus(this)
        val sb = StringBuilder("Tâches finies :\n")
        for (p in NETS) {
            val lim = Prefs.limit(this, p)
            sb.append(NET_LABEL[p]).append(" : ").append(Prefs.total(this, p)).append("   (lot ").append(Prefs.lot(this, p)).append("/").append(if (lim > 0) lim.toString() else "∞").append(")\n")
        }
        sb.append("Total : ").append(Prefs.doneAll(this)).append("   ·   Gagné : $").append(String.format(java.util.Locale.US, "%.4f", Prefs.gain(this)))
        counters.text = sb.toString()
    }

    private val tick = object : Runnable {
        override fun run() { refresh(); info.postDelayed(this, 1500) }
    }

    override fun onResume() { super.onResume(); tick.run() }
    override fun onPause() { super.onPause(); info.removeCallbacks(tick) }
}
