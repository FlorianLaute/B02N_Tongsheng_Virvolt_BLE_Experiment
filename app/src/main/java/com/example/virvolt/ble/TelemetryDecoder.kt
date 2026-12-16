package com.example.virvolt.ble

import com.example.virvolt.models.TelemetryData
import kotlin.math.abs

/**
 * Snapshot brut d'un type d'enregistrement télémétrie (cmd=0x06, id = frame.offset)
 * avec suivi des octets modifiés par rapport à la trame précédente.
 */
class TelemetryRecordSnapshot(
    val id: Int,
    val bytes: ByteArray,
    val changedIndices: Set<Int>,
    val updateCount: Int,
    val lastUpdatedMs: Long
) {
    fun toHexString(): String = bytes.joinToString(" ") { "%02X".format(it) }
}

/**
 * État décodé du tableau de bord vélo
 */
data class DecodedTelemetry(
    val speedKmh: Float = 0f,
    val batteryPercent: Int? = null,
    val pasLevel: Int? = null,
    val maxPasLevel: Int? = null,
    val headlightOn: Boolean? = null,
    val faultCode: Int = 0,
    val activeFault: BikeFaultInfo? = null,
    val rawOdometer: Long? = null,
    val odometerKm: Float? = null,
    val rawTripCounter: Long? = null,
    val tripKm: Float? = null,
    val totalRidingTimeSec: Long? = null,
    val totalFramesReceived: Int = 0,
    val lastFrameTimestampMs: Long = 0L,
    val records: Map<Int, TelemetryRecordSnapshot> = emptyMap()
)

/**
 * Décodeur de télémétrie BFIOT B02N
 *
 * - id=1 (21 octets) : bloc tableau de bord (confirmé sur vélo)
 *   - pos 0 (u8)          : code défaut moteur/contrôleur (0x00 = OK)
 *   - pos 4 (u8)          : état phare / lumière (0 = OFF, != 0 = ON)
 *   - pos 5 (u8)          : niveau PAS courant
 *   - pos 6 (u8)          : niveau PAS max (ex. 5)
 *   - pos 7 (u8)          : batterie % (0..100, ex. 0x64 = 100%)
 *   - pos 9..10 (u16_le)  : vitesse brute (en 0,1 km/h, ex. 9A 00 = 154 = 15,4 km/h)
 *   - pos 11..14 (u32_le) : trajet journalier / singleRange (en 0,01 km, ex. 33318 = 333,18 km)
 *   - pos 15..18 (u32_le) : odomètre total / wholeRange (en 0,01 km, incrémente à l'identique du TRIP)
 * - id=9 (16 octets) : bloc temps & statistiques (confirmé sur vélo)
 *   - pos 0..3 (u32_le)   : temps total de roulage en secondes
 */
class TelemetryDecoder(
    @Volatile var odoScaleFactor: Float = 0.01f,
    @Volatile var tripScaleFactor: Float = 0.01f
) {
    private val previousPayloads = mutableMapOf<Int, ByteArray>()
    private val recordSnapshots = mutableMapOf<Int, TelemetryRecordSnapshot>()
    private var lastOdometerTimestampMs: Long = 0L
    private var current = DecodedTelemetry()

    @Synchronized
    fun reset() {
        previousPayloads.clear()
        recordSnapshots.clear()
        lastOdometerTimestampMs = 0L
        current = DecodedTelemetry()
    }

    @Synchronized
    fun updateScales(odoScale: Float, tripScale: Float): DecodedTelemetry {
        odoScaleFactor = odoScale
        tripScaleFactor = tripScale
        current = current.copy(
            odometerKm = current.rawOdometer?.let { it * odoScaleFactor },
            tripKm = current.rawTripCounter?.let { it * tripScaleFactor }
        )
        return current
    }

    @Synchronized
    fun onTelemetry(data: TelemetryData): DecodedTelemetry {
        val payload = data.data
        val prev = previousPayloads[data.id]
        val changed = mutableSetOf<Int>()
        if (prev != null) {
            val maxLen = maxOf(prev.size, payload.size)
            for (i in 0 until maxLen) {
                val oldByte = prev.getOrNull(i)
                val newByte = payload.getOrNull(i)
                if (oldByte != newByte) {
                    changed.add(i)
                }
            }
        }

        val count = (recordSnapshots[data.id]?.updateCount ?: 0) + 1
        val snapshot = TelemetryRecordSnapshot(
            id = data.id,
            bytes = payload.copyOf(),
            changedIndices = changed,
            updateCount = count,
            lastUpdatedMs = data.timestamp
        )
        previousPayloads[data.id] = payload.copyOf()
        recordSnapshots[data.id] = snapshot

        var speedKmh = current.speedKmh
        var batteryPercent = current.batteryPercent
        var pasLevel = current.pasLevel
        var maxPasLevel = current.maxPasLevel
        var headlightOn = current.headlightOn
        var faultCode = current.faultCode
        var rawOdometer = current.rawOdometer
        var rawTrip = current.rawTripCounter
        var totalRidingTimeSec = current.totalRidingTimeSec

        when (data.id) {
            1 -> {
                if (payload.isNotEmpty()) {
                    faultCode = payload[0].toInt() and 0xFF
                }
                if (payload.size >= 5) {
                    headlightOn = (payload[4].toInt() and 0xFF) != 0
                }
                if (payload.size >= 6) {
                    val pas = payload[5].toInt() and 0xFF
                    if (pas in 0..9) {
                        pasLevel = pas
                    }
                }
                if (payload.size >= 7) {
                    val maxPas = payload[6].toInt() and 0xFF
                    if (maxPas in 1..9) {
                        maxPasLevel = maxPas
                    }
                }
                if (payload.size >= 8) {
                    val bat = payload[7].toInt() and 0xFF
                    if (bat in 0..100) {
                        batteryPercent = bat
                    }
                }
                if (payload.size >= 11) {
                    val rawSpeed = readU16Le(payload, 9)
                    if (rawSpeed <= 999) {
                        speedKmh = rawSpeed / 10f
                    }
                }
                if (payload.size >= 15) {
                    rawTrip = readU32Le(payload, 11)
                } else if (payload.size >= 13) {
                    rawTrip = readU16Le(payload, 11).toLong()
                }
                if (payload.size >= 19) {
                    val candidateOdo = readU32Le(payload, 15)
                    val prevOdo = rawOdometer
                    val dtMs = (data.timestamp - lastOdometerTimestampMs).coerceAtLeast(1L)
                    val isGlitchJump = prevOdo != null &&
                        dtMs < 5_000L &&
                        abs(candidateOdo - prevOdo) > 5_000L
                    if (!isGlitchJump) {
                        rawOdometer = candidateOdo
                        lastOdometerTimestampMs = data.timestamp
                    }
                }
            }
            9 -> {
                // Bloc statistiques (16 octets) : pos 0..3 (u32_le) = temps total de roulage en secondes
                if (payload.size >= 16) {
                    totalRidingTimeSec = readU32Le(payload, 0)
                }
            }
        }

        current = DecodedTelemetry(
            speedKmh = speedKmh,
            batteryPercent = batteryPercent,
            pasLevel = pasLevel,
            maxPasLevel = maxPasLevel,
            headlightOn = headlightOn,
            faultCode = faultCode,
            activeFault = B02nFaultDecoder.decode(faultCode),
            rawOdometer = rawOdometer,
            odometerKm = rawOdometer?.let { it * odoScaleFactor },
            rawTripCounter = rawTrip,
            tripKm = rawTrip?.let { it * tripScaleFactor },
            totalRidingTimeSec = totalRidingTimeSec,
            totalFramesReceived = current.totalFramesReceived + 1,
            lastFrameTimestampMs = data.timestamp,
            records = recordSnapshots.toMap()
        )
        return current
    }

    companion object {
        fun readU16Le(bytes: ByteArray, offset: Int): Int {
            return (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8)
        }

        fun readU32Le(bytes: ByteArray, offset: Int): Long {
            return (bytes[offset].toLong() and 0xFFL) or
                ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
                ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
                ((bytes[offset + 3].toLong() and 0xFFL) shl 24)
        }
    }
}
