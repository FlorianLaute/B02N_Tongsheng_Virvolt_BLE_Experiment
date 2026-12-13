package com.example.virvolt.ble

enum class FaultSeverity {
    WARNING,
    CRITICAL
}

data class BikeFaultInfo(
    val code: Int,
    val title: String,
    val description: String,
    val advice: String,
    val severity: FaultSeverity
) {
    val formattedCode: String
        get() = "E%02d (0x%02X)".format(code, code)
}

/**
 * Décodeur des codes d'erreur moteur / contrôleur Tongsheng (TSDZ2/Virvolt) & écran Huiye B02N.
 * Code 0x00 = aucune anomalie.
 */
object B02nFaultDecoder {

    fun decode(code: Int): BikeFaultInfo? {
        if (code <= 0) return null

        return when (code) {
            0x01, 21, 0x21 -> BikeFaultInfo(
                code = code,
                title = "Surintensité contrôleur",
                description = "Courant anormal détecté dans le contrôleur moteur.",
                advice = "Coupe puis rallume le vélo. Si le défaut persiste, vérifie le câblage moteur.",
                severity = FaultSeverity.CRITICAL
            )
            0x02, 22, 0x22 -> BikeFaultInfo(
                code = code,
                title = "Défaut accélérateur / commande",
                description = "Signal hors plage sur la gâchette ou commande au guidon.",
                advice = "Vérifie que la commande revient bien à zéro et contrôle son connecteur.",
                severity = FaultSeverity.WARNING
            )
            0x03, 23, 0x23 -> BikeFaultInfo(
                code = code,
                title = "Défaut phase moteur",
                description = "Coupure ou court-circuit sur une phase du moteur.",
                advice = "Arrête l'assistance et contrôle le connecteur principal du moteur.",
                severity = FaultSeverity.CRITICAL
            )
            0x04, 24, 0x24 -> BikeFaultInfo(
                code = code,
                title = "Défaut capteur Hall moteur",
                description = "Le contrôleur ne reçoit plus le signal des capteurs Hall internes.",
                advice = "Redémarre le système ; vérifie le câble moteur si l'erreur revient.",
                severity = FaultSeverity.CRITICAL
            )
            0x05, 25, 0x25 -> BikeFaultInfo(
                code = code,
                title = "Capteur de frein actif",
                description = "Un levier de frein (coupure moteur) reste détecté comme actionné.",
                advice = "Relâche les freins et vérifie le jeu des capteurs de levier.",
                severity = FaultSeverity.WARNING
            )
            0x06, 26, 0x26 -> BikeFaultInfo(
                code = code,
                title = "Sous-tension batterie",
                description = "Tension batterie trop basse (protection contre la décharge profonde).",
                advice = "Baisse le niveau PAS ou coupe l'assistance et recharge la batterie.",
                severity = FaultSeverity.CRITICAL
            )
            0x07, 27, 0x27 -> BikeFaultInfo(
                code = code,
                title = "Surtension batterie",
                description = "Tension d'alimentation supérieure au seuil autorisé par le contrôleur.",
                advice = "Vérifie la batterie utilisée (tension nominale 36V / 48V compatible).",
                severity = FaultSeverity.CRITICAL
            )
            0x08, 28, 0x28 -> BikeFaultInfo(
                code = code,
                title = "Défaut capteur de couple",
                description = "Signal anormal sur le capteur de couple (pédalier Tongsheng).",
                advice = "Allume le vélo sans appuyer sur les pédales (calibration du zéro au démarrage).",
                severity = FaultSeverity.WARNING
            )
            0x09, 29, 0x29 -> BikeFaultInfo(
                code = code,
                title = "Surchauffe moteur / contrôleur",
                description = "Température interne élevée détectée.",
                advice = "Réduis le niveau PAS et laisse refroidir quelques minutes.",
                severity = FaultSeverity.CRITICAL
            )
            0x0A, 0x10, 30, 0x30 -> BikeFaultInfo(
                code = code,
                title = "Erreur communication B02N ↔ contrôleur",
                description = "Perte de communication UART entre l'écran et le contrôleur moteur.",
                advice = "Vérifie le connecteur étanche (5 broches) entre l'écran B02N et le faisceau.",
                severity = FaultSeverity.CRITICAL
            )
            0x0B, 0x0C, 0x11 -> BikeFaultInfo(
                code = code,
                title = "Défaut capteur de vitesse",
                description = "Signal vitesse roue absent ou incohérent.",
                advice = "Vérifie l'alignement entre l'aimant de rayon et le capteur sur la base arrière.",
                severity = FaultSeverity.WARNING
            )
            else -> BikeFaultInfo(
                code = code,
                title = "Code défaut vélo ($code)",
                description = "Le contrôleur ou l'écran B02N signale une anomalie (code 0x%02X).".format(code),
                advice = "Redémarre le vélo et consulte l'inspecteur télémétrie (bloc id=1) si le défaut persiste.",
                severity = FaultSeverity.WARNING
            )
        }
    }
}
