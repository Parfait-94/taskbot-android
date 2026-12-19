package com.taskbot.pr

import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore

class ShotInfo(val uri: Uri, val name: String, val platform: String, val ts: Long)

/**
 * Preuve : capture d'écran de la page du réseau (enregistrée dans Galerie > Pictures/TaskBot), puis dépôt dans le site
 * en passant par le sélecteur de photos d'Android (équivalent du « coller la capture » du bot PC).
 */
class Proof(private val b: BotService, private val e: Engine) {
    @Volatile var shot: ShotInfo? = null

    private fun hostOk(s: Snap, plat: String): Boolean {
        if (s.pkg !in BotService.BROWSERS) return false
        if (s.url.isNotEmpty()) return Cfg.HOST_URL[plat]!!.containsMatchIn(s.url)
        return !e.onPrPage(s)
    }

    /** capture de la page du réseau de la tâche (jamais pr.social ni une autre page) : adresse vérifiée avant ET après */
    fun capture(plat: String): Boolean {
        clear()
        for (i in 0 until 4) {
            if (!e.running) return false
            if (!hostOk(b.snap(), plat)) { e.sleep(500); continue }
            e.sleep(500L + i * 400L)                      // page entièrement chargée et peinte
            val bmp = b.takeShot() ?: continue
            if (!hostOk(b.snap(), plat)) continue
            val info = save(bmp, plat)
            if (info != null) { shot = info; return true }
        }
        return false
    }

    private fun save(bmp: Bitmap, plat: String): ShotInfo? {
        return try {
            val name = "taskbot_" + System.currentTimeMillis() + ".jpg"
            val v = ContentValues()
            v.put(MediaStore.Images.Media.DISPLAY_NAME, name)
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/TaskBot")
            v.put(MediaStore.Images.Media.IS_PENDING, 1)
            val uri = b.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
            b.contentResolver.openOutputStream(uri)?.use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 90, out) }
            val done = ContentValues(); done.put(MediaStore.Images.Media.IS_PENDING, 0)
            b.contentResolver.update(uri, done, null, null)
            ShotInfo(uri, name, plat, System.currentTimeMillis())
        } catch (_: Exception) { null }
    }

    fun waitShot(ms: Long): ShotInfo? {
        val t0 = System.currentTimeMillis()
        while (shot == null && System.currentTimeMillis() - t0 < ms && e.running) e.sleep(250)
        return shot
    }

    fun clear() {
        val s = shot ?: return
        shot = null
        try { b.contentResolver.delete(s.uri, null, null) } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- dépôt dans le sélecteur de photos
    private val pickerIds = Regex("photo_picker|picker_bitmap|selectable_item|bitmap_view|photopicker")
    private fun internalPicker(s: Snap) = s.all.any { pickerIds.containsMatchIn(it.vid) }
    private fun inBrowser(s: Snap) = s.pkg in BotService.BROWSERS && !internalPicker(s)
    private val skipLabel = Regex("camera|appareil photo|parcourir|browse|dossier|folder|menu|fermer|close|retour|back|navigate|rechercher|search|more options|plus d'options|annuler|cancel|album|tout afficher|compte|account|profil")
    private val confirmWords = arrayOf("ajouter", "add", "terminer", "done", "selectionner", "select", "ok", "choisir", "ouvrir", "open", "valider", "confirmer")

    private fun chooseImage(s: Snap): Nd? {
        // 1) notre fichier par son nom (le plus récent d'abord)
        val byName = s.list { Regex("taskbot_(\\d+)").containsMatchIn(it.label) }
            .sortedByDescending { Regex("taskbot_(\\d+)").find(it.label)!!.groupValues[1].toLongOrNull() ?: 0L }
        byName.firstOrNull()?.let { return it }
        // 2) grille de photos : première vignette (la plus récente)
        val min = b.dp(60)
        val cells = s.list { n ->
            n.rect.top > s.sh * 0.10 && n.w >= min && n.h >= min && n.w < s.sw * 0.7 && !skipLabel.containsMatchIn(n.label) &&
                (n.clickable || n.cls.contains("Image") || Regex("photo|image|screenshot|capture|cliche").containsMatchIn(n.label)) && n.cls.let { !it.contains("Button") || n.label.contains("photo") }
        }
        return cells.sortedWith(compareBy({ it.rect.top / 20 }, { it.rect.left })).firstOrNull()
    }

    /** ouvre le sélecteur du site (« Ajouter une capture »), choisit la capture la plus récente et valide. Renvoie la méthode ou null. */
    fun attach(): String? {
        val s0 = b.snap()
        val target = e.findAddBtn(s0) ?: e.findZone(s0) ?: return null
        b.click(target)
        // attendre le sélecteur (autre application, ou fenêtre interne du navigateur)
        val pk = e.until(9000, 300) { s -> if ((s.pkg.isNotEmpty() && s.pkg !in BotService.BROWSERS && s.pkg != b.packageName) || internalPicker(s)) s.pkg else null }
        if (pk == null) return null
        e.sleep(1300)
        for (round in 0 until 5) {
            if (!e.running) return null
            var s = b.snap()
            if (inBrowser(s)) break
            val img = chooseImage(s)
            if (img != null) { b.click(img, false); e.sleep(900) }
            s = b.snap()
            if (inBrowser(s)) break
            val ok = s.first { n -> n.label.length < 25 && n.exact(*confirmWords) && n.clickTarget() != null }
            if (ok != null) { b.click(ok, false); e.sleep(900) }
        }
        e.until(8000, 300) { s -> if (inBrowser(s)) true else null } ?: return null
        e.sleep(1200)
        val s = b.snap()
        val accepted = (e.proofCount(s) ?: 0) > 0 || s.text.contains("taskbot_") || e.findZone(s) == null
        return if (accepted) "sélecteur de photos" else null
    }
}
