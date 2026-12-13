package com.example.virvolt.ble

/**
 * Codes d'icônes de manœuvre de l'écran Huiye/Virvolt B02N
 * (rétro-ingénierés depuis LD2/N6;.a de BIKEGO)
 */
object B02nNavIcon {
    const val NONE = 0
    const val STRAIGHT = 1
    const val LEFT = 2
    const val RIGHT = 3
    const val SLIGHT_LEFT = 4
    const val SLIGHT_RIGHT = 5
    const val SHARP_LEFT = 6
    const val SHARP_RIGHT = 7
    const val UTURN = 8
    const val ARRIVE = 10

    fun fromModifier(modifier: String?): Int {
        if (modifier.isNullOrEmpty()) return ARRIVE
        return when (modifier.lowercase()) {
            "straight" -> STRAIGHT
            "left" -> LEFT
            "right" -> RIGHT
            "slight left" -> SLIGHT_LEFT
            "slight right" -> SLIGHT_RIGHT
            "sharp left" -> SHARP_LEFT
            "sharp right" -> SHARP_RIGHT
            "uturn" -> UTURN
            "complete" -> ARRIVE
            else -> NONE
        }
    }

    fun fromOsrmManeuver(type: String, modifier: String): Int {
        val t = type.lowercase()
        val m = modifier.lowercase()
        return when {
            t == "arrive" -> ARRIVE
            m.isNotBlank() -> {
                val mapped = fromModifier(m)
                if (mapped == NONE) STRAIGHT else mapped
            }
            t == "depart" || t == "continue" || t == "new name" -> STRAIGHT
            t == "roundabout" || t == "rotary" || t == "exit roundabout" -> RIGHT
            else -> STRAIGHT
        }
    }

    /**
     * Convertit un code de manœuvre Valhalla (1..37) vers l'icône B02N correspondante
     */
    fun fromValhallaType(valhallaType: Int): Int = when (valhallaType) {
        4, 5, 6 -> ARRIVE // kDestination, kDestinationRight, kDestinationLeft
        9, 18, 20, 23 -> SLIGHT_RIGHT // kSlightRight, kRampRight, kExitRight, kStayRight
        10 -> RIGHT // kRight
        11 -> SHARP_RIGHT // kSharpRight
        12, 13 -> UTURN // kUturnRight, kUturnLeft
        14 -> SHARP_LEFT // kSharpLeft
        15 -> LEFT // kLeft
        16, 19, 21, 24 -> SLIGHT_LEFT // kSlightLeft, kRampLeft, kExitLeft, kStayLeft
        26, 27 -> RIGHT // kRoundaboutEnter, kRoundaboutExit
        else -> STRAIGHT // kStart, kBecomes, kContinue, kStayStraight, kMerge, etc.
    }

    fun symbol(iconCode: Int): String = when (iconCode) {
        STRAIGHT -> "↑"
        LEFT -> "←"
        RIGHT -> "→"
        SLIGHT_LEFT -> "↖"
        SLIGHT_RIGHT -> "↗"
        SHARP_LEFT -> "↙"
        SHARP_RIGHT -> "↘"
        UTURN -> "↺"
        ARRIVE -> "🏁"
        else -> "•"
    }
}

/**
 * Encodeur de trames de projection navigation BFIOT pour l'écran B02N
 * (rétro-ingénieré depuis LO3/m;.e, LT3/z;, LS4/b; et NavigationMainActivity de BIKEGO).
 *
 * Enveloppe : 55 AA | LEN | 0x11 (SRC) | 0xF1 (DST) | 0x03 (CMD) | 0x00 (OFF) | PAYLOAD | CS_LO CS_HI
 * - START  : payload 2 octets  = [seq=1, 0x01]
 * - UPDATE : payload 18 octets = [seq, 0x02, curDist(u24_le), curIcon(u8),
 *                                 nextDist(u24_le), nextIcon(u8),
 *                                 nextNextDist(u24_le), nextNextIcon(u8),
 *                                 totalRemainDist(u32_le)]
 * - STOP   : payload 2 octets  = [seq, 0x03]
 */
object B02nNavigationProtocol {

    const val DST_NAVIGATION: Byte = 0xF1.toByte()
    const val CMD_NAVIGATION: Byte = 0x03
    const val OFFSET_NAVIGATION: Int = 0x00

    const val STATE_START: Byte = 0x01
    const val STATE_UPDATE: Byte = 0x02
    const val STATE_STOP: Byte = 0x03

    fun buildStartPayload(seq: Int = 1): ByteArray =
        byteArrayOf(seq.toByte(), STATE_START)

    fun buildStopPayload(seq: Int): ByteArray =
        byteArrayOf(seq.toByte(), STATE_STOP)

    fun buildUpdatePayload(
        seq: Int,
        curStepRetainDistanceM: Int,
        curIconType: Int,
        nextStepDistanceM: Int,
        nextIconType: Int,
        nextNextStepDistanceM: Int,
        nextNextIconType: Int,
        pathRetainDistanceM: Int
    ): ByteArray {
        val cur = curStepRetainDistanceM.coerceAtLeast(0)
        val next = nextStepDistanceM.coerceAtLeast(0)
        val nextNext = nextNextStepDistanceM.coerceAtLeast(0)
        val total = pathRetainDistanceM.coerceAtLeast(0)

        return byteArrayOf(
            seq.toByte(),
            STATE_UPDATE,
            (cur and 0xFF).toByte(),
            ((cur shr 8) and 0xFF).toByte(),
            ((cur shr 16) and 0xFF).toByte(),
            curIconType.toByte(),
            (next and 0xFF).toByte(),
            ((next shr 8) and 0xFF).toByte(),
            ((next shr 16) and 0xFF).toByte(),
            nextIconType.toByte(),
            (nextNext and 0xFF).toByte(),
            ((nextNext shr 8) and 0xFF).toByte(),
            ((nextNext shr 16) and 0xFF).toByte(),
            nextNextIconType.toByte(),
            (total and 0xFF).toByte(),
            ((total shr 8) and 0xFF).toByte(),
            ((total shr 16) and 0xFF).toByte(),
            ((total shr 24) and 0xFF).toByte()
        )
    }

    fun buildFrame(payload: ByteArray): ByteArray {
        val len = payload.size.toByte()
        val body = byteArrayOf(
            len,
            0x11.toByte(),
            DST_NAVIGATION,
            CMD_NAVIGATION,
            OFFSET_NAVIGATION.toByte()
        ) + payload

        var sum = 0
        for (b in body) {
            sum += b.toInt() and 0xFF
        }
        val cs = 0xFFFF xor (sum and 0xFFFF)
        val csLo = (cs and 0xFF).toByte()
        val csHi = ((cs shr 8) and 0xFF).toByte()

        return byteArrayOf(0x55.toByte(), 0xAA.toByte()) + body + byteArrayOf(csLo, csHi)
    }
}
