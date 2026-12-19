package com.taskbot.pr

class Res(val ok: Boolean, val needShot: Boolean, val reason: String = "")

/** Actions sur Instagram / TikTok / YouTube / Snapchat (équivalent de social.js). Elles s'exécutent dans la page du réseau ouverte par la tâche. */
class Social(private val b: BotService, private val e: Engine) {
    @Volatile var expect: String? = null
    private var kind = "auto"

    private fun sleep(ms: Long) = e.sleep(ms)
    private fun rand(a: Long, c: Long) = a + (Math.random() * (c - a)).toLong()
    private fun <T> waitFor(ms: Long, step: Long = 150, f: (Snap) -> T?): T? = e.until(ms, step, f)
    private fun click(n: Nd?) = b.click(n)
    private fun clickables(s: Snap) = s.list { it.clickTarget() != null || it.cls.contains("Button") }

    private val unavailable = listOf(
        "sorry.*page isn't available", "page isn't available", "cette page n'est pas disponible", "page non disponible", "user not found",
        "utilisateur introuvable", "compte introuvable", "compte n'existe pas", "doesn't exist", "n'existe pas", "video unavailable",
        "video indisponible", "video introuvable", "this video isn't available", "private account", "compte prive", "content not available",
        "couldn't find this account", "aucun utilisateur", "profile not found", "profil introuvable", "this channel doesn't have any content",
        "cette chaine ne contient aucun contenu", "this video has been removed", "cette video a ete supprimee", "this video is private",
        "cette video est privee", "video non disponible").map { Regex(it) }
    private fun isUnavailablePage(s: Snap): Boolean {
        if (s.pkg !in BotService.BROWSERS) return false
        val t = s.text.take(3000)
        return unavailable.any { it.containsMatchIn(t) }
    }

    fun run(plat: String, k: String): Res {
        kind = k
        val s0 = waitFor(15000, 200) { s -> if (e.isSocialPage(s, null)) s else null } ?: return Res(false, false, "lien $plat : onglet non ouvert")
        // RÈGLE : la page ouverte doit être du réseau de la tâche. Sinon on n'agit PAS (pas de suivi / like sur le mauvais réseau).
        if (!e.isSocialPage(s0, plat)) return Res(false, false, "RESUME:onglet d'un autre réseau pour une tâche $plat")
        sleep(1500)
        if (isUnavailablePage(b.snap())) return Res(false, false, "compte ou vidéo introuvable")
        sleep(rand(150, 350))
        return try {
            when (plat) {
                "instagram" -> instagram()
                "tiktok" -> tiktok()
                "youtube" -> youtube()
                "snapchat" -> snapchat()
                else -> Res(false, false, "réseau inconnu")
            }
        } catch (x: JobFail) { throw x } catch (x: Exception) { Res(false, false, "erreur : " + x.message) }
    }

    /** met l'élément à l'écran (au centre) */
    private fun showCentered(n: Nd?): Boolean {
        if (n == null) return false
        for (i in 0 until 3) {
            b.ensureVisible(n)
            sleep(350)
            try { n.node.refresh(); n.node.getBoundsInScreen(n.rect) } catch (_: Exception) {}
            if (n.h > 0 && n.rect.top >= 0 && n.rect.bottom <= b.sh) return true
        }
        return false
    }

    // ================================================================ Instagram
    private val IG_LIKE = Regex("^(j'aime|like|me gusta|mi piace|gefallt mir|curtir|gostar)$")
    private val IG_UNLIKE = Regex("(n'aime plus|unlike|ya no me gusta|non mi piace piu|nicht mehr gefallt|descurtir)")
    private val IG_COMMENT = Regex("^(commenter|comment|commentaire|comentar|comentario|kommentieren|commenta)$")
    private class Heart(val nd: Nd, val liked: Boolean)

    /** icône J'aime de la PUBLICATION (les petits cœurs des commentaires sont plus bas) : la plus haute de l'écran */
    private fun igHeart(s: Snap): Heart? {
        val min = b.dp(16)
        val c = s.list { it.w >= min && it.h >= min && it.label.length < 60 && it.rect.top > s.sh * 0.08 && (IG_LIKE.containsMatchIn(it.label) || (IG_UNLIKE.containsMatchIn(it.label) && it.label.length < 40)) }
            .sortedWith(compareBy({ it.rect.top / 10 }, { it.rect.left }))
        val n = c.firstOrNull() ?: return null
        return Heart(n, IG_UNLIKE.containsMatchIn(n.label))
    }
    private fun igComment(s: Snap): Nd? = s.list { it.w >= b.dp(16) && IG_COMMENT.containsMatchIn(it.label) && it.rect.top > s.sh * 0.08 }
        .sortedWith(compareBy({ it.rect.top / 10 }, { it.rect.left })).firstOrNull()

    private fun commentUI(plat: String): Res {
        var ok = false
        when (plat) {
            "instagram" -> {
                val f = waitFor(15000) { igComment(it) }
                if (f != null) { showCentered(f); click(f); sleep(900); ok = true }
                else {
                    val btn = b.snap().first { Regex("commenter|commentaire|comment$|add a comment|ajouter un commentaire").containsMatchIn(it.ld) && !Regex("voir les commentaires|view comments|comments:").containsMatchIn(it.ld) }
                    if (btn != null) { click(btn); sleep(800); ok = true }
                }
            }
            "tiktok" -> ok = ttComments()
            "youtube" -> ok = ytComments()
            "snapchat" -> {
                val btn = b.snap().first { Regex("comment|commentaire|reply|repondre").containsMatchIn(it.label) && it.clickTarget() != null }
                if (btn != null) { click(btn); sleep(900); ok = true }
            }
        }
        sleep(800)
        if (!ok && plat != "youtube" && plat != "tiktok") return Res(false, true, "bouton commentaire introuvable")
        sleep(500)
        return Res(true, true)
    }

    private val FOLLOW_RE = Regex("^(s'abonner|suivre|follow|follow back|s'abonner en retour|suivre en retour)$")
    private val ALREADY_RE = Regex("^(abonne|abonne\\(e\\)|following|requested|demande|demande envoyee|suivi|suivi\\(e\\)|message|amis|friends)$")
    private class Fol(val nd: Nd?, val already: Boolean)
    private fun igFollow(s: Snap): Fol? {
        val cl = clickables(s)
        for (el in cl) { if (FOLLOW_RE.containsMatchIn(el.ld)) return Fol(el, false); if (ALREADY_RE.containsMatchIn(el.ld)) return Fol(null, true) }
        for (el in cl) { if (el.label.length > 40) continue; if (FOLLOW_RE.containsMatchIn(el.label)) return Fol(el, false); if (ALREADY_RE.containsMatchIn(el.label)) return Fol(null, true) }
        for (el in cl) {
            if (el.label.length > 50) continue
            if (Regex("\\b(s'abonner|suivre|follow)\\b").containsMatchIn(el.label) && !Regex("abonnes|followers|following|abonne\\b").containsMatchIn(el.label)) return Fol(el, false)
        }
        return null
    }

    private fun instagram(): Res {
        val s = b.snap()
        if (Regex("accounts/login|accounts/emailsignup").containsMatchIn(s.url)) return Res(false, false, "non connecté à Instagram")
        if (kind == "comment") return commentUI("instagram")

        // like : cœur de la PUBLICATION, cliqué une seule fois, vérifié (« Je n'aime plus »)
        if (kind == "like" || Regex("/(p|reel|reels|tv)/").containsMatchIn(s.url)) {
            val heart = waitFor(15000) { igHeart(it) } ?: return Res(false, true, "bouton like introuvable")
            showCentered(heart.nd); sleep(250)
            if (!heart.liked) {
                click(heart.nd)
                var ok = waitFor(5000) { x -> igHeart(x)?.takeIf { it.liked } }
                if (ok == null) {            // un 2e essai (le 1er clic peut tomber pendant le chargement)
                    val again = igHeart(b.snap())
                    if (again != null && !again.liked) click(again.nd)
                    ok = waitFor(5000) { x -> igHeart(x)?.takeIf { it.liked } }
                }
                if (ok == null) return Res(false, true, "like non confirmé")
            }
            sleep(300)
            igHeart(b.snap())?.let { showCentered(it.nd) }
            sleep(500)
            return Res(true, true)
        }

        // profil → abonnement
        sleep(rand(400, 800))
        var found = waitFor(20000) { igFollow(it) }
        if (found == null) { b.scrollPage(true); sleep(400); found = igFollow(b.snap()) }
        if (found == null) return Res(false, false, "bouton S'abonner introuvable")
        if (found.already) return Res(true, false)
        sleep(rand(150, 400))
        click(found.nd)
        sleep(400)
        val dlg = igFollow(b.snap())
        if (dlg != null && !dlg.already) { click(dlg.nd); sleep(300) }
        val ok = waitFor(10000) { x -> igFollow(x)?.takeIf { it.already } }
        return Res(ok != null, false, if (ok != null) "" else "abonnement non confirmé")
    }

    // ================================================================ TikTok
    private val TT_FOLLOW = listOf("follow", "s'abonner", "suivre", "follow back")
    private val TT_ALREADY = listOf("following", "abonne", "abonne(e)", "amis", "friends", "suivi", "message")
    private fun ttBtn(s: Snap, list: List<String>): Nd? = clickables(s).firstOrNull { it.exact(*list.toTypedArray()) }
    private fun ttWall(): String? {
        val t = b.snap().text.take(4000)
        if (Regex("drag the slider|verify to continue|faites glisser|captcha|puzzle").containsMatchIn(t)) return "TikTok : vérification anti-robot (captcha) à faire à la main"
        if (Regex("log in to tiktok|log in to follow|connectez-vous|se connecter a tiktok|sign up for tiktok|inscrivez-vous").containsMatchIn(t)) return "TikTok : non connecté (connectez-vous dans le navigateur)"
        return null
    }
    private fun ttListOpen(s: Snap) = s.first { Regex("ajouter un commentaire|add comment|^commentaires?\\b|^comments?\\b|\\d+ commentaires?|\\d+ comments?").containsMatchIn(it.label) && it.label.length < 60 && it.rect.top > s.sh * 0.1 } != null

    private fun ttComments(): Boolean {
        sleep(2500)
        // fenêtres gênantes (cookies, « Se connecter », « Pas maintenant »)
        for (i in 0 until 3) {
            val bad = b.snap().first { it.clickTarget() != null && Regex("^(refuser les cookies facultatifs|decline optional cookies|pas maintenant|not now|continuer en tant qu'invite|continue as guest|fermer|close)$").containsMatchIn(it.label) }
            if (bad == null) break
            click(bad); sleep(400)
        }
        if (waitFor(1800, 200) { if (ttListOpen(it)) true else null } == true) { sleep(600); return true }    // déjà ouvert : un clic le FERMERAIT
        val find = { s: Snap -> s.first { it.clickTarget() != null && Regex("(read or add comments|lire ou ajouter des commentaires|comments?|commentaires?)").containsMatchIn(it.ld) && !Regex("like|j'aime|share|partager").containsMatchIn(it.ld) } }
        val icon = waitFor(10000) { find(it) } ?: return ttListOpen(b.snap())
        click(icon)
        if (waitFor(2500, 200) { if (ttListOpen(it)) true else null } == null) {        // le clic a pu FERMER un panneau déjà ouvert : un 2e clic le rouvre
            click(find(b.snap()) ?: icon)
            waitFor(3000, 200) { if (ttListOpen(it)) true else null }
        }
        sleep(800)
        return true
    }

    private fun tiktok(): Res {
        if (kind == "comment") return commentUI("tiktok")
        if (kind == "like") return Res(false, false, "like TikTok ignoré (jamais traité)")     // aucun clic, aucune action
        // TikTok : le bot NE CLIQUE PAS sur « Suivre ». Aucun bouton Suivre / Abonné : on abandonne.
        val has = waitFor(12000) { ttBtn(it, TT_ALREADY) ?: ttBtn(it, TT_FOLLOW) }
        if (has == null) return Res(false, false, ttWall() ?: "bouton S'abonner introuvable (TikTok)")
        waitFor(3000) { ttBtn(it, TT_ALREADY) }        // laisse 3 s pour un suivi manuel, sans jamais cliquer
        sleep(900)
        return Res(true, true)
    }

    // ================================================================ YouTube
    private fun expandDescription(): Boolean {
        val s = b.snap()
        val more = s.first { Regex("^(\\.\\.\\.|…)?\\s*(more|plus|voir plus|afficher plus|show more|\\.\\.\\.more|…more|\\.\\.\\.plus)$").containsMatchIn(it.label) && it.clickTarget() != null }
        if (more != null) { click(more); sleep(900) }
        return true
    }

    private val RECENT = Regex("(\\b0? ?(seconds?|secondes?)\\b|\\b\\d+ (seconds?|secondes?|minutes?)\\b|just now|a l'instant|moments? ago)")
    private fun ytRecent(s: Snap): Nd? = s.first { RECENT.containsMatchIn(it.label) && Regex("ago|il y a|just now|a l'instant|moment").containsMatchIn(it.label) && it.label.length < 120 }

    private fun ytComments(): Boolean {
        // 1) descendre jusqu'à la zone des commentaires (chargement paresseux de YouTube)
        val header = { s: Snap -> s.first { Regex("^(commentaires?|comments?)\\b").containsMatchIn(it.label) && it.label.length < 60 && it.clickTarget() != null } }
        for (i in 0 until 10) {
            val s = b.snap()
            if (header(s) != null || Regex("comments are turned off|comments are disabled|les commentaires sont desactives|commentaires desactives|comments off").containsMatchIn(s.text)) break
            b.scrollPage(true, s); sleep(300)
        }
        val s1 = b.snap()
        // 2) commentaires désactivés / zone absente → description développée
        if (Regex("comments are turned off|comments are disabled|les commentaires sont desactives|commentaires desactives|comments off").containsMatchIn(s1.text) || header(s1) == null) return expandDescription()
        // 3) ouvrir le panneau des commentaires (version mobile) puis cadrer le haut de la liste
        click(header(s1)); sleep(1500)
        // 4) le commentaire publié (« il y a 0 seconde », « 2 minutes ago »…) doit être visible
        val mine = waitFor(15000, 400) { ytRecent(it) }
        if (mine != null) { showCentered(mine); sleep(400); return true }
        if (b.snap().first { Regex("^(commentaires?|comments?)\\b").containsMatchIn(it.label) && it.label.length < 60 } == null) return expandDescription()
        return true
    }

    private fun youtube(): Res {
        if (kind == "comment" || kind == "like") {
            // bandeau de consentement cookies
        }
        val consent = { s: Snap -> s.first { it.clickTarget() != null && Regex("^(tout accepter|accepter tout|accept all|reject all|tout refuser|refuser tout|j'accepte|i agree)$").containsMatchIn(it.label) } }
        if (Regex("consent\\.").containsMatchIn(b.snap().url)) waitFor(8000) { consent(it) }
        consent(b.snap())?.let { click(it); sleep(1500) }
        if (kind == "comment" || kind == "like") {
            val player = waitFor(22000) { s -> if (s.first { Regex("like|j'aime|aimer cette video|subscribe|s'abonner|comments|commentaires").containsMatchIn(it.label) && it.clickTarget() != null } != null) true else null }
            if (player == null) return Res(false, false, "vidéo introuvable (YouTube)")
        }
        if (kind == "comment") return commentUI("youtube")

        // like : bouton J'aime de la vidéo (pas ceux des commentaires), attente de l'état « aimé », cadrage
        val s0 = b.snap()
        if (kind == "like" || (kind == "auto" && Regex("watch|shorts|v=").containsMatchIn(s0.url))) {
            val likeRe = Regex("(like this video|aimer cette video|j'aime cette video|^like$|^j'aime$|^like\\b|^j'aime\\b)")
            val findLike = { s: Snap -> s.first { it.clickTarget() != null && likeRe.containsMatchIn(it.label) && !Regex("dislike|n'aime pas|comment").containsMatchIn(it.label) } }
            val likeBtn = waitFor(22000) { findLike(it) } ?: return Res(false, true, "bouton like YouTube introuvable")
            val pressed = { s: Snap -> val n = findLike(s); (n != null && n.checked) || s.first { Regex("^(unlike|je n'aime plus|retirer mon j'aime|remove like)").containsMatchIn(it.label) } != null }
            if (!pressed(b.snap())) {
                click(likeBtn)
                waitFor(4000, 200) { if (pressed(it)) true else null }
                sleep(300)
            }
            showCentered(findLike(b.snap()) ?: likeBtn)
            sleep(500)
            return Res(true, true)
        }

        // abonnement : clic « S'abonner », attente de l'état « Abonné », bouton centré avant la capture
        sleep(rand(300, 700))
        val subRe = Regex("^(s'abonner|subscribe|abonner)$|^(s'abonner|subscribe)\\b")
        val subbedRe = Regex("^(abonne|abonne\\(e\\)|subscribed|abonnement)$|^(unsubscribe|se desabonner|desabonner|cancel subscription)")
        class St(val nd: Nd, val already: Boolean)
        val findSub = { s: Snap ->
            val cl = s.list { it.clickTarget() != null && it.label.length < 80 }
            cl.firstOrNull { subbedRe.containsMatchIn(it.label) || subbedRe.containsMatchIn(it.ld) }?.let { St(it, true) }
                ?: cl.firstOrNull { subRe.containsMatchIn(it.label) || subRe.containsMatchIn(it.ld) }?.let { St(it, false) }
        }
        val first = waitFor(25000) { findSub(it) } ?: return Res(false, false, "bouton S'abonner YouTube introuvable")
        var target = first.nd
        if (!first.already) {
            click(first.nd); sleep(700)
            val confirm = b.snap().first { it.clickTarget() != null && Regex("^(s'abonner|subscribe|confirmer|confirm)$").containsMatchIn(it.label) && it !== first.nd }
            if (confirm != null && findSub(b.snap())?.already != true) { click(confirm); sleep(500) }
            val now = waitFor(7000, 200) { x -> findSub(x)?.takeIf { it.already } }
            if (now != null) target = now.nd
        }
        showCentered(target)
        sleep(500)
        return Res(true, true)
    }

    // ================================================================ Snapchat
    private fun snapchat(): Res {
        if (kind == "comment") return commentUI("snapchat")
        val addRe = Regex("^(add|ajouter|suivre|s'abonner|follow|subscribe)$")
        val addedRe = Regex("^(added|ami|friend|following|abonne|message)$")
        sleep(rand(400, 800))
        val btns = clickables(b.snap())
        var target: Nd? = null
        for (x in btns) {
            if (addedRe.containsMatchIn(x.label)) { sleep(400); return Res(true, true) }
            if (addRe.containsMatchIn(x.label)) { target = x; break }
        }
        if (target == null) return Res(false, true, "bouton Snapchat introuvable")
        click(target); sleep(900); sleep(300)
        return Res(true, true)
    }
}
