package com.taskbot.pr

import android.content.Context
import android.content.SharedPreferences

val NETS = listOf("instagram", "tiktok", "youtube", "snapchat")
val NET_LABEL = mapOf("instagram" to "Instagram", "tiktok" to "TikTok", "youtube" to "YouTube", "snapchat" to "Snapchat")

/** Réglages et compteurs du bot (conservés même après arrêt ou redémarrage du téléphone). */
object Prefs {
    private fun sp(c: Context): SharedPreferences = c.getSharedPreferences("taskbot", Context.MODE_PRIVATE)
    private fun getD(c: Context, k: String, d: Double) = if (sp(c).contains(k)) java.lang.Double.longBitsToDouble(sp(c).getLong(k, 0L)) else d
    private fun putD(c: Context, k: String, v: Double) = sp(c).edit().putLong(k, java.lang.Double.doubleToRawLongBits(v)).apply()

    fun durMin(c: Context) = sp(c).getInt("durMin", 1440)
    fun setDurMin(c: Context, v: Int) = sp(c).edit().putInt("durMin", v).apply()

    /** case « réseau autorisé » */
    fun enabled(c: Context, p: String) = sp(c).getBoolean("en_$p", true)
    fun setEnabled(c: Context, p: String, v: Boolean) = sp(c).edit().putBoolean("en_$p", v).apply()
    /** décoché à la main : jamais réactivé par le bot */
    fun userOff(c: Context, p: String) = sp(c).getBoolean("uoff_$p", false)
    fun setUserOff(c: Context, p: String, v: Boolean) = sp(c).edit().putBoolean("uoff_$p", v).apply()
    /** désactivé automatiquement par une limite : réactivé à la fin de la limite */
    fun autoOff(c: Context, p: String) = sp(c).getBoolean("aoff_$p", false)
    fun setAutoOff(c: Context, p: String, v: Boolean) = sp(c).edit().putBoolean("aoff_$p", v).apply()

    /** Limite de tâches du réseau (0 = illimité) */
    fun limit(c: Context, p: String) = sp(c).getInt("lim_$p", 0)
    fun setLimit(c: Context, p: String, v: Int) = sp(c).edit().putInt("lim_$p", v).apply()
    /** Pause (minutes) quand la limite est atteinte */
    fun pause(c: Context, p: String) = sp(c).getInt("pau_$p", Cfg.DEFAULT_PAUSE_MIN)
    fun setPause(c: Context, p: String, v: Int) = sp(c).edit().putInt("pau_$p", v).apply()

    /** Tâches finies depuis le début (jamais remis à zéro automatiquement) */
    fun total(c: Context, p: String) = sp(c).getInt("tot_$p", 0)
    fun doneAll(c: Context) = sp(c).getInt("done", 0)
    /** Tâches du lot en cours (pour la limite) */
    fun lot(c: Context, p: String) = sp(c).getInt("lot_$p", 0)
    fun setLot(c: Context, p: String, v: Int) = sp(c).edit().putInt("lot_$p", v).apply()

    /** tâche terminée : totaux, lot, gain estimé */
    fun addDone(c: Context, p: String, price: Double) {
        sp(c).edit().putInt("tot_$p", total(c, p) + 1).putInt("lot_$p", lot(c, p) + 1).putInt("done", doneAll(c) + 1).apply()
        putD(c, "earned", earned(c) + price)
    }

    fun earned(c: Context) = getD(c, "earned", 0.0)
    fun gain(c: Context) = getD(c, "gain", 0.0)
    fun setGain(c: Context, v: Double) = putD(c, "gain", v)
    fun startBalance(c: Context): Double? = if (sp(c).contains("startBal")) getD(c, "startBal", 0.0) else null
    fun setStartBalance(c: Context, v: Double?) { if (v == null) sp(c).edit().remove("startBal").apply() else putD(c, "startBal", v) }
    fun balSrc(c: Context) = sp(c).getString("balSrc", null)
    fun setBalSrc(c: Context, v: String?) = sp(c).edit().putString("balSrc", v).apply()

    /** pause d'un réseau (limite du site ou limite du bot) */
    fun pauseUntil(c: Context, p: String) = sp(c).getLong("pu_$p", 0L)
    fun pauseSrc(c: Context, p: String) = sp(c).getString("ps_$p", "") ?: ""
    fun pauseAt(c: Context, p: String) = sp(c).getLong("pa_$p", 0L)
    fun setPauseInfo(c: Context, p: String, until: Long, src: String, at: Long) =
        sp(c).edit().putLong("pu_$p", until).putString("ps_$p", src).putLong("pa_$p", at).apply()
    fun clearPause(c: Context, p: String) = sp(c).edit().putLong("pu_$p", 0L).putString("ps_$p", "").apply()
    /** quota à recharger 5 s avant la fin de la pause */
    fun pausedFor(c: Context, p: String) = sp(c).getBoolean("pf_$p", false)
    fun setPausedFor(c: Context, p: String, v: Boolean) = sp(c).edit().putBoolean("pf_$p", v).apply()

    fun startedAt(c: Context) = sp(c).getLong("startedAt", 0L)
    fun setStartedAt(c: Context, v: Long) = sp(c).edit().putLong("startedAt", v).apply()
    fun firstStart(c: Context) = sp(c).getLong("firstStart", 0L)
    fun setFirstStart(c: Context, v: Long) = sp(c).edit().putLong("firstStart", v).apply()

    fun wantRun(c: Context) = sp(c).getBoolean("wantRun", false)
    fun setWantRun(c: Context, v: Boolean) = sp(c).edit().putBoolean("wantRun", v).apply()

    fun lastStatus(c: Context) = sp(c).getString("status", "arrêté") ?: "arrêté"
    fun setLastStatus(c: Context, v: String) = sp(c).edit().putString("status", v).apply()

    fun panelCollapsed(c: Context) = sp(c).getBoolean("collapsed", false)
    fun setPanelCollapsed(c: Context, v: Boolean) = sp(c).edit().putBoolean("collapsed", v).apply()

    /** liens déjà faits (jamais refaits avant 24 h) : « lien|date; lien|date » */
    @Synchronized fun links(c: Context): MutableMap<String, Long> {
        val out = HashMap<String, Long>()
        val now = System.currentTimeMillis()
        for (e in (sp(c).getString("links", "") ?: "").split(';')) {
            val i = e.lastIndexOf('|'); if (i <= 0) continue
            val t = e.substring(i + 1).toLongOrNull() ?: continue
            if (now - t < Cfg.LINK_TTL) out[e.substring(0, i)] = t
        }
        return out
    }
    @Synchronized fun markLink(c: Context, key: String) {
        val m = links(c); m[key] = System.currentTimeMillis()
        val txt = m.entries.sortedByDescending { it.value }.take(400).joinToString(";") { it.key + "|" + it.value }
        sp(c).edit().putString("links", txt).apply()
    }

    /** remise à zéro (compteurs, gain, pauses). Le bot doit être arrêté. */
    fun resetCounters(c: Context, balance: Double?, src: String?) {
        val e = sp(c).edit()
        for (p in NETS) { e.putInt("tot_$p", 0); e.putInt("lot_$p", 0); e.putLong("pu_$p", 0L); e.putBoolean("pf_$p", false) }
        e.putInt("done", 0)
        e.apply()
        putD(c, "earned", 0.0); putD(c, "gain", 0.0)
        setStartBalance(c, balance); setBalSrc(c, src)
    }
}
