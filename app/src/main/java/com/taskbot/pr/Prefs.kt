package com.taskbot.pr

import android.content.Context
import android.content.SharedPreferences

val NETS = listOf("instagram", "tiktok", "youtube", "snapchat")
val NET_LABEL = mapOf("instagram" to "Instagram", "tiktok" to "TikTok", "youtube" to "YouTube", "snapchat" to "Snapchat")

/** Réglages et compteurs du bot (conservés même après arrêt ou redémarrage du téléphone). */
object Prefs {
    private fun sp(c: Context): SharedPreferences = c.getSharedPreferences("taskbot", Context.MODE_PRIVATE)

    fun durMin(c: Context) = sp(c).getInt("durMin", 1440)
    fun setDurMin(c: Context, v: Int) = sp(c).edit().putInt("durMin", v).apply()

    fun enabled(c: Context, p: String) = sp(c).getBoolean("en_$p", true)
    fun setEnabled(c: Context, p: String, v: Boolean) = sp(c).edit().putBoolean("en_$p", v).apply()

    /** Limite de tâches du réseau (0 = illimité) */
    fun limit(c: Context, p: String) = sp(c).getInt("lim_$p", 0)
    fun setLimit(c: Context, p: String, v: Int) = sp(c).edit().putInt("lim_$p", v).apply()

    /** Pause (minutes) quand la limite est atteinte */
    fun pause(c: Context, p: String) = sp(c).getInt("pau_$p", 15)
    fun setPause(c: Context, p: String, v: Int) = sp(c).edit().putInt("pau_$p", v).apply()

    /** Tâches finies depuis le début (jamais remis à zéro automatiquement) */
    fun total(c: Context, p: String) = sp(c).getInt("tot_$p", 0)
    fun addTotal(c: Context, p: String) = sp(c).edit().putInt("tot_$p", total(c, p) + 1).apply()

    /** Tâches du lot en cours pour la limite */
    fun lot(c: Context, p: String) = sp(c).getInt("lot_$p", 0)
    fun setLot(c: Context, p: String, v: Int) = sp(c).edit().putInt("lot_$p", v).apply()

    fun pauseUntil(c: Context, p: String) = sp(c).getLong("pu_$p", 0L)
    fun setPauseUntil(c: Context, p: String, v: Long) = sp(c).edit().putLong("pu_$p", v).apply()

    fun startedAt(c: Context) = sp(c).getLong("startedAt", 0L)
    fun setStartedAt(c: Context, v: Long) = sp(c).edit().putLong("startedAt", v).apply()

    fun wantRun(c: Context) = sp(c).getBoolean("wantRun", false)
    fun setWantRun(c: Context, v: Boolean) = sp(c).edit().putBoolean("wantRun", v).apply()

    fun lastStatus(c: Context) = sp(c).getString("status", "arrêté") ?: "arrêté"
    fun setLastStatus(c: Context, v: String) = sp(c).edit().putString("status", v).apply()

    fun resetCounters(c: Context) {
        val e = sp(c).edit()
        for (p in NETS) { e.putInt("tot_$p", 0); e.putInt("lot_$p", 0); e.putLong("pu_$p", 0L) }
        e.apply()
    }
}
