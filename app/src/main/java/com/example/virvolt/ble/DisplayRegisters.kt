package com.example.virvolt.ble

import kotlinx.coroutines.delay

/**
 * Définition d'un registre connu de la table ÉCRAN (DST = 0x10)
 */
class DisplayRegisterEntry(
    val offset: Int,
    val length: Int,
    val label: String,
    val writable: Boolean,
    val rawBytes: ByteArray? = null
) {
    fun hexValue(): String = rawBytes?.joinToString(" ") { "%02X".format(it) } ?: "—"

    fun decodedPreview(): String {
        val bytes = rawBytes ?: return "Non lu"
        return when {
            bytes.size == 1 -> "u8 = ${bytes[0].toInt() and 0xFF}"
            bytes.size == 2 -> "u16_le = ${TelemetryDecoder.readU16Le(bytes, 0)}"
            bytes.size == 4 -> "u32_le = ${TelemetryDecoder.readU32Le(bytes, 0)}"
            offset == 15 -> {
                val ascii = bytes
                    .map { it.toInt() and 0xFF }
                    .filter { it in 32..126 }
                    .map { it.toChar() }
                    .joinToString("")
                if (ascii.isNotBlank()) "ASCII: \"$ascii\"" else hexValue()
            }
            else -> "${bytes.size} octets"
        }
    }

    fun withBytes(bytes: ByteArray?): DisplayRegisterEntry =
        DisplayRegisterEntry(offset, length, label, writable, bytes)
}

/**
 * Schéma et utilitaires de lecture/écriture pour la table 0x10 de l'écran B02N.
 * Ne lit jamais de DST != 0x10 (cf. §5 : cela ferait tomber le lien BLE).
 */
object DisplayRegisters {

    val defaultSchema: List<DisplayRegisterEntry> = listOf(
        DisplayRegisterEntry(0, 4, "Challenge (auth)", writable = false),
        DisplayRegisterEntry(4, 2, "Registre 4", writable = false),
        DisplayRegisterEntry(6, 2, "Registre 6", writable = false),
        DisplayRegisterEntry(8, 6, "Registre 8", writable = false),
        DisplayRegisterEntry(14, 1, "Registre 14", writable = false),
        DisplayRegisterEntry(15, 33, "Série / Firmware", writable = false),
        DisplayRegisterEntry(48, 2, "Registre 48", writable = false),
        DisplayRegisterEntry(50, 1, "Rapport télémétrie (enableReport)", writable = true),
        DisplayRegisterEntry(51, 1, "Réglage 51 (luminosité / unités ?)", writable = true),
        DisplayRegisterEntry(52, 1, "Réglage 52", writable = true),
        DisplayRegisterEntry(53, 1, "Réglage 53", writable = true),
        DisplayRegisterEntry(54, 3, "Réglages 54..56", writable = false),
        DisplayRegisterEntry(57, 1, "Commande 57 (phare ?)", writable = true),
        DisplayRegisterEntry(58, 4, "Registre 58 (volatil)", writable = false),
        DisplayRegisterEntry(62, 4, "Heure Unix (keepalive)", writable = false),
        DisplayRegisterEntry(66, 4, "Registre 66 (volatil)", writable = false),
        DisplayRegisterEntry(70, 4, "Registre 70 (volatil)", writable = false),
        DisplayRegisterEntry(80, 2, "Réglage 80", writable = false),
        DisplayRegisterEntry(82, 1, "Réglage 82 (limite vitesse / roue ?)", writable = true),
        DisplayRegisterEntry(83, 1, "Réglage 83", writable = true),
        DisplayRegisterEntry(84, 1, "Réglage 84", writable = true),
        DisplayRegisterEntry(85, 1, "Réglage 85", writable = true),
        DisplayRegisterEntry(86, 1, "Réglage 86", writable = true)
    )

    suspend fun readAll(client: VirvoltClient): List<DisplayRegisterEntry> {
        val result = mutableListOf<DisplayRegisterEntry>()
        for (entry in defaultSchema) {
            if (!client.isConnected()) {
                result.add(entry)
                continue
            }
            val bytes = client.readDisplayRegister(entry.offset, entry.length)
            result.add(entry.withBytes(bytes))
            delay(60L)
        }
        return result
    }
}
