package com.example.virvolt.data.local

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BikeProfileBackup(
    val macAddress: String,
    val displayName: String,
    val wheelDiameterInches: Float = 27.5f,
    val odoScaleFactor: Float = 0.1f,
    val tripScaleFactor: Float = 0.01f,
    val headlightOffset: Int = 57,
    val lastConnectedMs: Long = 0L
)

@Serializable
data class DestinationBackup(
    val label: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val isFavorite: Boolean,
    val lastUsedMs: Long,
    val useCount: Int = 1
)

@Serializable
data class TripBackup(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val durationSec: Long,
    val distanceKm: Float,
    val maxSpeedKmh: Float,
    val avgSpeedKmh: Float,
    val startOdoRaw: Long? = null,
    val endOdoRaw: Long? = null,
    val deviceAddress: String = "",
    val trackJson: String = "",
    val elevationGainM: Float = 0f,
    val startBatteryPercent: Int? = null,
    val endBatteryPercent: Int? = null,
    val metricsJson: String = ""
)

@Serializable
data class VirvoltBackupPayload(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val bikeProfiles: List<BikeProfileBackup> = emptyList(),
    val destinations: List<DestinationBackup> = emptyList(),
    val trips: List<TripBackup> = emptyList()
)

data class BackupRestoreSummary(
    val bikesImported: Int,
    val destinationsImported: Int,
    val tripsImported: Int
)

/**
 * Export / Import JSON complet (profils vélos, favoris, historique et trajets).
 */
object BackupCodec {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(
        bikeProfiles: List<BikeProfileEntity>,
        destinations: List<SavedDestinationEntity>,
        trips: List<TripEntity>,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val payload = VirvoltBackupPayload(
            schemaVersion = 1,
            exportedAtMs = exportedAtMs,
            bikeProfiles = bikeProfiles.map {
                BikeProfileBackup(
                    macAddress = it.macAddress,
                    displayName = it.displayName,
                    wheelDiameterInches = it.wheelDiameterInches,
                    odoScaleFactor = it.odoScaleFactor,
                    tripScaleFactor = it.tripScaleFactor,
                    headlightOffset = it.headlightOffset,
                    lastConnectedMs = it.lastConnectedMs
                )
            },
            destinations = destinations.map {
                DestinationBackup(
                    label = it.label,
                    address = it.address,
                    latitude = it.latitude,
                    longitude = it.longitude,
                    isFavorite = it.isFavorite,
                    lastUsedMs = it.lastUsedMs,
                    useCount = it.useCount
                )
            },
            trips = trips.map {
                TripBackup(
                    startTimeMs = it.startTimeMs,
                    endTimeMs = it.endTimeMs,
                    durationSec = it.durationSec,
                    distanceKm = it.distanceKm,
                    maxSpeedKmh = it.maxSpeedKmh,
                    avgSpeedKmh = it.avgSpeedKmh,
                    startOdoRaw = it.startOdoRaw,
                    endOdoRaw = it.endOdoRaw,
                    deviceAddress = it.deviceAddress,
                    trackJson = it.trackJson,
                    elevationGainM = it.elevationGainM,
                    startBatteryPercent = it.startBatteryPercent,
                    endBatteryPercent = it.endBatteryPercent,
                    metricsJson = it.metricsJson
                )
            }
        )
        return json.encodeToString(payload)
    }

    fun decode(rawJson: String): Result<VirvoltBackupPayload> {
        return try {
            val payload = json.decodeFromString<VirvoltBackupPayload>(rawJson)
            Result.success(payload)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
