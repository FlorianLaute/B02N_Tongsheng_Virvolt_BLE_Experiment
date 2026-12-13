package com.example.virvolt.ble

data class ParsedBikeQr(
    val macAddress: String,
    val deviceName: String
)

/**
 * Parseur générique de QR code d'écran vélo Virvolt / Huiye B02N.
 * Supporte :
 * - MAC standard avec ':' ou '-' (ex. "AA:BB:CC:DD:EE:FF", "AA-BB-CC-DD-EE-FF")
 * - URL ou JSON contenant la MAC (ex. "https://...?mac=AABBCCDDEEFF", "{\"mac\":\"AA:BB:...\"}")
 * - Chaîne brute de 12 caractères hexadécimaux (ex. "AABBCCDDEEFF")
 */
object BikeQrParser {

    private val COLON_OR_DASH_MAC = Regex("""([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}""")
    private val LABELED_COMPACT_MAC = Regex("""(?i)(?:mac|addr|ble|bt)[=:"'\s_-]*([0-9A-Fa-f]{12})""")
    private val STANDALONE_COMPACT_MAC = Regex("""(?<![0-9A-Fa-f])([0-9A-Fa-f]{12})(?![0-9A-Fa-f])""")
    private val NAME_FIELD = Regex("""(?i)(?:name|bike|model)[=:"'\s]+([A-Za-z0-9 _-]{2,24})""")

    fun parse(rawValue: String?): ParsedBikeQr? {
        val text = rawValue?.trim().orEmpty()
        if (text.isEmpty()) return null

        val extractedName = NAME_FIELD.find(text)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: "VIRVOLT"

        // 1. Format XX:XX:XX:XX:XX:XX ou XX-XX-XX-XX-XX-XX
        COLON_OR_DASH_MAC.find(text)?.let { match ->
            val normalized = match.value.replace('-', ':').uppercase()
            return ParsedBikeQr(macAddress = normalized, deviceName = extractedName)
        }

        // 2. Format clé=XXXXXXXXXXXX (ex. mac=AABBCCDDEEFF)
        LABELED_COMPACT_MAC.find(text)?.let { match ->
            val hex = match.groupValues[1].uppercase()
            return ParsedBikeQr(macAddress = formatCompactMac(hex), deviceName = extractedName)
        }

        // 3. Format brut 12 caractères hexadécimaux
        STANDALONE_COMPACT_MAC.find(text)?.let { match ->
            val hex = match.groupValues[1].uppercase()
            return ParsedBikeQr(macAddress = formatCompactMac(hex), deviceName = extractedName)
        }

        return null
    }

    private fun formatCompactMac(hex12: String): String {
        return hex12.chunked(2).joinToString(":")
    }
}
