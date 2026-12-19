package com.taskbot.pr

/** Configuration (équivalent de config.js du bot Edge v2.8.20). Textes comparés sans accents ni majuscules. */
object Cfg {
    const val LIST_URL = "https://pr.social/tasks"
    const val MY_URL = "https://pr.social/my-tasks"

    const val ATTEMPT_TTL = 20 * 60_000L        // une tâche déjà tentée est ignorée 20 min
    const val LINK_TTL = 24 * 3600_000L         // un même lien n'est jamais refait avant 24 h
    const val SCARCE = 3                        // tâche commentaire / abonnement avec ≤ 3 places : clic immédiat
    const val SETTLE_MS = 80L                   // dès qu'une tâche apparaît : on attend ce délai puis on clique la mieux payée
    const val DWELL_ALL = 800L
    const val DWELL_OTHER = 600L
    const val LOAD_GRACE = 1200L
    const val RELOAD_IDLE_MS = 120_000L         // aucune tâche pendant 2 min : rechargement de la page
    const val VERIF_WAIT_MS = 150_000L
    const val SOCIAL_TIMEOUT = 75_000L
    const val POLL_MS = 30L
    const val DEFAULT_PAUSE_MIN = 15

    val START = listOf("commencer", "commence", "demarrer la tache", "start", "begin")
    val VALIDATE = listOf("valider", "validate", "verifier", "verify", "soumettre", "submit", "confirmer",
        "verifier mon abonnement", "confirmer votre abonnement", "confirmez votre abonnement", "reverifier", "re-verifier",
        "reessayer", "envoyer", "envoyer pour verification", "envoyer la verification")
    val BROKEN = listOf("le lien ne fonctionne pas", "lien ne fonctionne pas", "link not working", "link doesn't work", "lien invalide", "signaler le lien")
    val KEEP = listOf("garder la tache", "garde la tache", "garder le tache", "keep the task", "keep task")
    val NEXT = listOf("tache suivante", "next task", "suivant", "afficher d'autres taches", "afficher d autres taches", "autres taches")
    val VERIFY_WORDS = listOf("verifier mon abonnement", "verifier l'abonnement", "verifier l abonnement", "verifier abonnement",
        "envoyer la verification", "envoyer pour verification", "soumettre pour verification", "reverifier", "verifier", "verify")

    // flux par défaut (abonnement). Les tâches commentaire / like écrasent via flow()
    fun flow(platform: String, kind: String): List<String> {
        if (kind == "comment") return listOf("open", "start", "copy", "link", "wait", "upload", "validate")
        if (kind == "like") {
            if (platform == "youtube") return listOf("open", "start", "link", "wait", "upload", "validate")
            if (platform == "instagram") return listOf("open", "start", "link", "wait", "validate")
        }
        return when (platform) {
            "tiktok" -> listOf("open", "start", "link", "wait", "broken", "keep", "upload", "validate")
            "youtube", "snapchat" -> listOf("open", "start", "link", "wait", "upload", "validate")
            else -> listOf("open", "start", "link", "wait", "validate")
        }
    }

    val PRIORITY = listOf("youtube", "tiktok", "instagram", "snapchat")
    val KEYWORDS = mapOf("instagram" to listOf("instagram"), "tiktok" to listOf("tiktok", "tik tok"),
        "youtube" to listOf("youtube", "youtu.be"), "snapchat" to listOf("snapchat"))
    val HOST_URL = mapOf("instagram" to Regex("instagram\\.com|instagr\\.am"), "tiktok" to Regex("tiktok\\.com"),
        "youtube" to Regex("youtube\\.com|youtu\\.be"), "snapchat" to Regex("snapchat\\.com"))
    val APP_PKG = mapOf("instagram" to "com.instagram.android", "tiktok" to "com.zhiliaoapp.musically",
        "youtube" to "com.google.android.youtube", "snapchat" to "com.snapchat.android")
    val APP_PKGS = setOf("com.instagram.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.google.android.youtube", "com.snapchat.android")

    val TAB_NAMES = mapOf("tous les reseaux" to "all", "instagram" to "instagram", "tiktok" to "tiktok", "youtube" to "youtube", "snapchat" to "snapchat")
    val TAB_LABEL = mapOf("all" to "Tous", "instagram" to "Instagram", "tiktok" to "TikTok", "youtube" to "YouTube", "snapchat" to "Snapchat")
    private const val TAB_ALT = "tous les reseaux|instagram|tiktok|youtube|snapchat"
    val TAB_RE = Regex("^($TAB_ALT)\\s*(\\d+)(\\s+.{1,40})?$")
    val HEAD_RE = Regex("^($TAB_ALT)\\s*(\\d+)\\s*taches?")
    val LOCK_RE = Regex("associez un compte")

    val NOT_TASK_RE = Regex("(taches premium|tache premium|premium|surf\\b|visites? de sites?|ouvertes?\\s*:|jusqu'?a \\$|associez un compte|une pause pour proteger)")
    val PLACES_TAKEN_RE = Regex("toutes les places sont prises|places sont prises|derniere place|quelqu.?un vient de prendre")
    val VERIF_PENDING_RE = Regex("abonnements sont en cours de verification|en cours de verification|veuillez patienter quelques minutes|nous verifions les abonnements")
    val ACTIVE_PANEL_RE = Regex("tache commencee|ouvrez le profil|ouvrir le profil|ajoutez une capture|annuler la tache|le lien ne fonctionne pas")

    val PROGRESS_RE = Regex("(il y a|vous avez|1|une) (une |1 )?tache(s)? (en cours|non terminee|a terminer|inachevee)|tache(s)? en cours (detectee|a terminer)|terminez d.abord|finish your current task|task in progress")
    val NO_PROGRESS_RE = Regex("aucune tache en cours|pas de tache en cours|0 tache en cours|no task in progress")
    val PANEL_TITLE_RE = Regex("(abonnement|commentaire|j'aime|like|follow)[a-z ]{0,30}(?: sur | on |\\s?·\\s?)(instagram|tiktok|tik tok|youtube|snapchat)")

    // chronomètres / limites affichés par le site
    val LIMIT_SOFT = Regex("(limite|limit|pause|patientez|reessay|retry|try again|prochaine tache|disponible dans|available in|revenez|cooldown)")
    val LIMIT_HARD = Regex("(limite atteinte|limit reached|quota atteint|en pause|temporairement indisponible|trop de taches)")
    val BANNER_RE = Regex("(limite|pause|patientez|reessay|prochaine tache|disponible dans|cooldown|available in|try again)")
    val TASK_TIMER_RE = Regex("(tache en cours|une tache en cours|temps restant|temps pour|terminer|expire|delai|time left|time remaining|complete the task|commencee il y a|annuler la tache|ouvrez le profil|ajoutez une capture|vous avez \\d+ ?min)")

    // preuve (capture)
    val ZONE_RE = Regex("deposez la capture|deposer la capture|collez-la|collez la capture|ctrl ?\\+ ?v|glissez.{0,20}capture|cliquez pour la choisir|appuyez (ici )?pour (ajouter|choisir|selectionner)|touchez pour")
    val ADD_RE = Regex("(ajouter|charger|joindre|telecharger|televerser|choisir|importer|upload|add|attach).{0,25}(capture|preuve|screenshot|image|photo|fichier|file)")
    val SEND_RE = Regex("(envoyer|soumettre|submit|send|valider|confirmer|verifier).{0,30}(verification|verif|preuve|capture|screenshot|abonnement|tache)|(envoyer|soumettre|submit|send).{0,20}(pour|a|to|for).{0,15}(verif|check|review)|^(envoyer|soumettre|submit|send|valider|verifier|reverifier|confirmer|terminer|finish)$")
    val NOT_RE = Regex("annuler|cancel|fermer|close|retour|suivant|next|signaler|lien ne fonctionne|garder")
    val COUNT_RE = Regex("(\\d+)\\s*(?:/\\s*\\d+\\s*)?captures?\\b")
    val PROOF_RE = Regex("envoyee? pour verification|en cours de verification|en verification|preuve envoyee|capture envoyee|envoyee avec succes|tache envoyee")
}
