package com.example.virvolt.navigation

import com.example.virvolt.ble.B02nNavIcon

/**
 * Planificateur d'annonces vocales en français pour le guidage vélo tour par tour.
 * Déclenche au plus 3 paliers par étape (pré-annonce ~250m, approche ~80m, immédiat <=35m)
 * sans jamais répéter la même annonce.
 */
class VoiceGuidancePlanner {

    private enum class Tier { FAR, NEAR, NOW }

    private var lastStepIndex: Int = -1
    private val announcedTiers = mutableSetOf<Tier>()
    private var announcedArrival: Boolean = false

    fun reset() {
        lastStepIndex = -1
        announcedTiers.clear()
        announcedArrival = false
    }

    fun onNavigationUpdate(update: NavigationProjectionUpdate): String? {
        if (update.arrived) {
            if (!announcedArrival) {
                announcedArrival = true
                return "Vous êtes arrivé à destination."
            }
            return null
        }

        if (update.currentStepIndex != lastStepIndex) {
            lastStepIndex = update.currentStepIndex
            announcedTiers.clear()
        }

        val dist = update.curStepRetainDistance
        val spokenAction = toSpokenFrench(update.currentInstruction, update.curIconType)

        return when {
            dist <= 35 && Tier.NOW !in announcedTiers -> {
                announcedTiers.add(Tier.NOW)
                announcedTiers.add(Tier.NEAR)
                announcedTiers.add(Tier.FAR)
                if (update.curIconType == B02nNavIcon.ARRIVE) {
                    "Votre destination est juste devant vous."
                } else {
                    "Maintenant, $spokenAction."
                }
            }
            dist in 45..110 && Tier.NEAR !in announcedTiers -> {
                announcedTiers.add(Tier.NEAR)
                announcedTiers.add(Tier.FAR)
                val rounded = roundDistance(dist)
                "Dans $rounded mètres, $spokenAction."
            }
            dist in 180..350 && Tier.FAR !in announcedTiers -> {
                announcedTiers.add(Tier.FAR)
                val rounded = roundDistance(dist)
                "Dans $rounded mètres, $spokenAction."
            }
            else -> null
        }
    }

    companion object {
        fun roundDistance(meters: Int): Int {
            return when {
                meters >= 100 -> ((meters + 25) / 50) * 50
                meters >= 20 -> ((meters + 5) / 10) * 10
                else -> meters.coerceAtLeast(10)
            }
        }

        /**
         * Adapte les instructions infinitives (ex. "Tourner à droite sur Rue X") en
         * forme naturelle parlée ("tournez à droite sur Rue X").
         */
        fun toSpokenFrench(instruction: String, iconCode: Int): String {
            val trimmed = instruction.trim().removeSuffix(".")
            if (trimmed.isEmpty()) {
                return when (iconCode) {
                    B02nNavIcon.LEFT -> "tournez à gauche"
                    B02nNavIcon.RIGHT -> "tournez à droite"
                    B02nNavIcon.SLIGHT_LEFT -> "serrez légèrement à gauche"
                    B02nNavIcon.SLIGHT_RIGHT -> "serrez légèrement à droite"
                    B02nNavIcon.SHARP_LEFT -> "tournez fortement à gauche"
                    B02nNavIcon.SHARP_RIGHT -> "tournez fortement à droite"
                    B02nNavIcon.UTURN -> "faites demi-tour"
                    B02nNavIcon.ARRIVE -> "vous approchez de votre destination"
                    else -> "continuez tout droit"
                }
            }

            val replacements = listOf(
                "Tourner " to "tournez ",
                "Continuer " to "continuez ",
                "Serrer " to "serrez ",
                "Faire " to "faites ",
                "Prendre " to "prenez ",
                "Suivre " to "suivez ",
                "Rester " to "restez ",
                "Quitter " to "quittez ",
                "Arrivée " to "arrivée "
            )
            for ((prefix, replacement) in replacements) {
                if (trimmed.startsWith(prefix)) {
                    return replacement + trimmed.removePrefix(prefix)
                }
            }
            return trimmed.replaceFirstChar { it.lowercase() }
        }
    }
}
