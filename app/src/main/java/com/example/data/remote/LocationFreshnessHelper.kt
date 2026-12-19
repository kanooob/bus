package com.example.data.remote

import android.location.Location
import android.os.Build
import android.os.SystemClock

/**
 * Validation des coordonnées GPS, de l'âge et de la précision d'une position avant usage
 * ou envoi vers un serveur distant.
 */
object LocationFreshnessHelper {
    const val MAX_LOCATION_AGE_MS: Long = 5 * 60 * 1000L // 5 minutes
    const val MAX_LOCATION_ACCURACY_METERS: Float = 200f // 200 mètres

    enum class Issue {
        INVALID_COORDS,
        STALE,
        LOW_ACCURACY
    }

    data class Evaluation(
        val isUsable: Boolean,
        val issue: Issue? = null,
        val ageMs: Long = Long.MAX_VALUE,
        val accuracyMeters: Float? = null
    ) {
        fun frenchMessage(): String = when (issue) {
            Issue.INVALID_COORDS -> "Coordonnées GPS invalides."
            Issue.STALE -> {
                val mins = (ageMs / 60_000L).coerceAtLeast(1L)
                "Position trop ancienne (~$mins min). Veuillez réactualiser la localisation."
            }
            Issue.LOW_ACCURACY -> {
                val acc = accuracyMeters?.toInt() ?: MAX_LOCATION_ACCURACY_METERS.toInt()
                "Position trop imprécise (±$acc m). Réessayez à l'extérieur."
            }
            null -> ""
        }
    }

    fun areCoordinatesValid(latitude: Double, longitude: Double): Boolean {
        if (latitude.isNaN() || longitude.isNaN()) return false
        if (latitude.isInfinite() || longitude.isInfinite()) return false
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return false
        if (latitude == 0.0 && longitude == 0.0) return false
        return true
    }

    fun evaluate(
        location: Location,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedRealtimeNanos: Long = SystemClock.elapsedRealtimeNanos(),
        maxAgeMs: Long = MAX_LOCATION_AGE_MS,
        maxAccuracyMeters: Float = MAX_LOCATION_ACCURACY_METERS
    ): Evaluation {
        if (!areCoordinatesValid(location.latitude, location.longitude)) {
            return Evaluation(isUsable = false, issue = Issue.INVALID_COORDS)
        }

        val ageMs = if (location.elapsedRealtimeNanos > 0L && nowElapsedRealtimeNanos >= location.elapsedRealtimeNanos) {
            (nowElapsedRealtimeNanos - location.elapsedRealtimeNanos) / 1_000_000L
        } else if (location.time > 0L) {
            val diff = nowWallMs - location.time
            if (diff < 0L) Long.MAX_VALUE else diff
        } else {
            Long.MAX_VALUE
        }

        val accuracy = if (location.hasAccuracy()) location.accuracy else null
        if (accuracy != null && (accuracy.isNaN() || accuracy < 0f || accuracy > maxAccuracyMeters)) {
            return Evaluation(
                isUsable = false,
                issue = Issue.LOW_ACCURACY,
                ageMs = ageMs,
                accuracyMeters = accuracy
            )
        }

        if (ageMs !in 0L..maxAgeMs) {
            return Evaluation(
                isUsable = false,
                issue = Issue.STALE,
                ageMs = ageMs,
                accuracyMeters = accuracy
            )
        }

        return Evaluation(
            isUsable = true,
            issue = null,
            ageMs = ageMs,
            accuracyMeters = accuracy
        )
    }

    fun isLocationFreshAndAccurate(
        location: Location?,
        maxAgeMs: Long = MAX_LOCATION_AGE_MS,
        maxAccuracyMeters: Float = MAX_LOCATION_ACCURACY_METERS
    ): Boolean {
        if (location == null) return false
        return evaluate(
            location = location,
            maxAgeMs = maxAgeMs,
            maxAccuracyMeters = maxAccuracyMeters
        ).isUsable
    }

    fun formatAgeLabel(ageMs: Long): String {
        if (ageMs == Long.MAX_VALUE || ageMs < 0L) return "âge inconnu"
        val minutes = ageMs / 60_000L
        return if (minutes < 1L) "à l'instant" else "il y a $minutes min"
    }

    @Suppress("UNUSED_PARAMETER")
    fun pickBestRecentLocation(candidates: List<Location>): Location? {
        return candidates
            .filter { areCoordinatesValid(it.latitude, it.longitude) }
            .maxWithOrNull { a, b ->
                val aOk = isLocationFreshAndAccurate(a)
                val bOk = isLocationFreshAndAccurate(b)
                when {
                    aOk && !bOk -> 1
                    !aOk && bOk -> -1
                    else -> {
                        val timeCmp = a.time.compareTo(b.time)
                        if (timeCmp != 0) timeCmp
                        else {
                            val aAcc = if (a.hasAccuracy()) a.accuracy else Float.MAX_VALUE
                            val bAcc = if (b.hasAccuracy()) b.accuracy else Float.MAX_VALUE
                            bAcc.compareTo(aAcc)
                        }
                    }
                }
            }
    }
}
