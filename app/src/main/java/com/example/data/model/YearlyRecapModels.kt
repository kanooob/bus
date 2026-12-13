package com.example.data.model

/**
 * Compteur détaillé pour un arrêt consulté durant l'année en cours.
 */
data class StopStatEntry(
    val stopKey: String,
    val stopId: String,
    val stopName: String,
    val count: Int
)

/**
 * Compteur détaillé pour une ligne de bus observée ou consultée durant l'année en cours.
 */
data class LineStatEntry(
    val lineRef: String,
    val lineName: String,
    val colorHex: String,
    val textColorHex: String,
    val iconUrl: String? = null,
    val count: Int
)

/**
 * Statistiques brutes détaillées de l'année en cours (ou d'une année non encore compactée).
 */
data class CurrentYearDetailedStats(
    val year: Int,
    val openingsCount: Int = 0,
    val stopCounts: Map<String, StopStatEntry> = emptyMap(),
    val lineCounts: Map<String, LineStatEntry> = emptyMap(),
    val hourCounts: Map<Int, Int> = emptyMap(),
    val dayOfWeekCounts: Map<Int, Int> = emptyMap(),
    val maxDelayMinutes: Int = 0,
    val cumulativeDelayMinutes: Int = 0,
    val delayObservationsCount: Int = 0,
    val delayedCount: Int = 0,
    val onTimeCount: Int = 0,
    val earlyCount: Int = 0
)

/**
 * Créneau horaire favori calculé à partir de la répartition horaire et journalière.
 */
data class TimeSlotSummary(
    val label: String,
    val shortLabel: String,
    val peakHour: Int,
    val peakHourCount: Int,
    val peakDayLabel: String? = null
)

/**
 * Arrêt classé dans le Top 3 d'une année.
 */
data class RankedStopStat(
    val stopId: String,
    val stopName: String,
    val count: Int
)

/**
 * Ligne classée avec son nom, badge et couleur officielle.
 */
data class RankedLineStat(
    val lineRef: String,
    val lineName: String,
    val colorHex: String,
    val textColorHex: String,
    val iconUrl: String? = null,
    val count: Int
)

/**
 * Résumé compacté (snapshot léger) d'une année passée ou snapshot calculé de l'année en cours.
 * Contient uniquement les résultats figés nécessaires aux récaps et comparaisons.
 */
data class YearlyRecapSnapshot(
    val year: Int,
    val totalOpenings: Int,
    val favoriteTimeSlot: TimeSlotSummary,
    val topStops: List<RankedStopStat>,
    val favoriteLine: RankedLineStat?,
    val topLines: List<RankedLineStat> = emptyList(),
    val maxDelayMinutes: Int,
    val cumulativeDelayMinutes: Int,
    val delayObservationsCount: Int = 0,
    val delayedCount: Int = 0,
    val onTimeCount: Int = 0,
    val earlyCount: Int = 0,
    val hourlyDistribution: List<Int> = List(24) { 0 },
    val isCompacted: Boolean = false,
    val compactedAtMs: Long? = null
)

/**
 * Comparaison entre l'année affichée et l'année précédente (Slide 5).
 */
data class YearComparisonSummary(
    val previousYear: Int,
    val currentYear: Int,
    val previousOpenings: Int,
    val currentOpenings: Int,
    val openingsDelta: Int,
    val openingsPercentChange: Int?,
    val previousFavoriteStop: RankedStopStat?,
    val currentFavoriteStop: RankedStopStat?,
    val stopChanged: Boolean,
    val previousFavoriteLine: RankedLineStat?,
    val currentFavoriteLine: RankedLineStat?,
    val lineChanged: Boolean,
    val previousCumulativeDelayMinutes: Int,
    val currentCumulativeDelayMinutes: Int
)

/**
 * Données complètes prêtes pour l'affichage des Stories d'une année.
 */
data class YearlyRecapPresentation(
    val snapshot: YearlyRecapSnapshot,
    val comparison: YearComparisonSummary?,
    val isCurrentYear: Boolean
)

/**
 * Entrée légère affichée dans Paramètres > Mes Récaps.
 */
data class YearlyRecapIndexItem(
    val year: Int,
    val totalOpenings: Int,
    val favoriteStopName: String?,
    val favoriteLine: RankedLineStat?,
    val cumulativeDelayMinutes: Int,
    val maxDelayMinutes: Int,
    val isCompacted: Boolean,
    val isCurrentYear: Boolean
)
