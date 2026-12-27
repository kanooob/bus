package com.example.data.local

import android.content.Context
import android.util.Log
import com.example.data.model.CurrentYearDetailedStats
import com.example.data.model.DepartureComparison
import com.example.data.model.GtfsStop
import com.example.data.model.LineStatEntry
import com.example.data.model.RankedLineStat
import com.example.data.model.RankedStopStat
import com.example.data.model.StopStatEntry
import com.example.data.model.TimeSlotSummary
import com.example.data.model.YearComparisonSummary
import com.example.data.model.YearlyRecapIndexItem
import com.example.data.model.YearlyRecapPresentation
import com.example.data.model.YearlyRecapSnapshot
import com.example.data.repository.IdelisRepository
import com.example.ui.components.IdelisDisplayFormatter
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Calendar
import java.util.LinkedHashMap
import java.util.Locale
import java.util.TimeZone

/**
 * Gestionnaire 100 % local (fichier JSON atomique) des statistiques annuelles façon Spotify Wrapped :
 * - Maintient les compteurs bruts détaillés pour l'année en cours (arrêts, lignes avec nom et couleur,
 *   répartition par heure et jour, nombre d'ouvertures, retard max et retard cumulé).
 * - Maintient des snapshots légers compactés pour chaque année passée déjà clôturée/consultée.
 * - Compacte automatiquement toute année révolue (< année courante) lors d'un changement d'année
 *   ou lors de la génération/consultation de son récap, puis supprime les compteurs bruts détaillés
 *   de cette ancienne année pour réduire l'empreinte disque.
 */
class YearlyRecapManager internal constructor(
    private val statsFile: File,
    private val nowProvider: () -> Calendar = {
        Calendar.getInstance(TimeZone.getTimeZone("Europe/Paris"))
    }
) {

    constructor(context: Context) : this(
        statsFile = File(context.applicationContext.filesDir, FILE_NAME)
    )

    private data class StoreState(
        val detailedYears: MutableMap<Int, CurrentYearDetailedStats> = linkedMapOf(),
        val compactedYears: MutableMap<Int, YearlyRecapSnapshot> = linkedMapOf()
    )

    private val lock = Any()

    // Déduplication en mémoire des passages déjà observés dans la journée pour ne pas compter
    // plusieurs fois le même bus lors du rafraîchissement automatique toutes les 60 secondes.
    private val observedPassageDelays = object : LinkedHashMap<String, Int>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean {
            return size > MAX_OBSERVED_PASSAGES_MEMORY
        }
    }

    // Anti-doublon à court terme (10 min) par couple (arrêt, ligne) lors des auto-refresh.
    private val recentLineObservationMs = LinkedHashMap<String, Long>(128, 0.75f, true)

    @Volatile
    private var cachedStore: StoreState? = null

    companion object {
        private const val TAG = "YearlyRecapManager"
        private const val FILE_NAME = "yearly_recap_stats.json"
        private const val SCHEMA_VERSION = 1
        private const val MAX_OBSERVED_PASSAGES_MEMORY = 600
        private const val LINE_OBSERVATION_COOLDOWN_MS = 10 * 60_000L

        private val DEFAULT_TIME_SLOT = TimeSlotSummary(
            label = "Matin (08h – 09h)",
            shortLabel = "08h – 09h",
            peakHour = 8,
            peakHourCount = 0,
            peakDayLabel = null
        )
    }

    fun getCurrentYear(): Int = nowProvider().get(Calendar.YEAR)

    fun isDecember(): Boolean = nowProvider().get(Calendar.MONTH) == Calendar.DECEMBER

    /**
     * Enregistre une ouverture de l'application (et optionnellement l'arrêt affiché au lancement).
     * Déclenche automatiquement la compaction si une année précédente est encore stockée en brut.
     */
    fun recordAppOpen(initialStop: GtfsStop? = null) {
        synchronized(lock) {
            val cal = nowProvider()
            val year = cal.get(Calendar.YEAR)
            val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)

            val store = getOrLoadStoreLocked()
            compactElapsedYearsLocked(store, year, cal.timeInMillis)

            val current = store.detailedYears[year] ?: CurrentYearDetailedStats(year = year)
            val updatedHours = current.hourCounts.toMutableMap().apply {
                this[hour] = (this[hour] ?: 0) + 1
            }
            val updatedDays = current.dayOfWeekCounts.toMutableMap().apply {
                this[dayOfWeek] = (this[dayOfWeek] ?: 0) + 1
            }
            val updatedStops = current.stopCounts.toMutableMap()
            if (initialStop != null && initialStop.stopName.isNotBlank()) {
                incrementStopEntry(updatedStops, initialStop)
            }

            store.detailedYears[year] = current.copy(
                openingsCount = current.openingsCount + 1,
                hourCounts = updatedHours,
                dayOfWeekCounts = updatedDays,
                stopCounts = updatedStops
            )
            persistStoreLocked(store)
        }
    }

    /**
     * Enregistre la sélection/consultation explicite d'un arrêt par l'utilisateur.
     */
    fun recordStopSelected(stop: GtfsStop) {
        if (stop.stopName.isBlank()) return
        synchronized(lock) {
            val cal = nowProvider()
            val year = cal.get(Calendar.YEAR)
            val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)

            val store = getOrLoadStoreLocked()
            compactElapsedYearsLocked(store, year, cal.timeInMillis)

            val current = store.detailedYears[year] ?: CurrentYearDetailedStats(year = year)
            val updatedStops = current.stopCounts.toMutableMap()
            incrementStopEntry(updatedStops, stop)

            val updatedHours = current.hourCounts.toMutableMap().apply {
                this[hour] = (this[hour] ?: 0) + 1
            }
            val updatedDays = current.dayOfWeekCounts.toMutableMap().apply {
                this[dayOfWeek] = (this[dayOfWeek] ?: 0) + 1
            }

            store.detailedYears[year] = current.copy(
                stopCounts = updatedStops,
                hourCounts = updatedHours,
                dayOfWeekCounts = updatedDays
            )
            persistStoreLocked(store)
        }
    }

    /**
     * Enregistre une interaction directe sur une ligne (clic sur un bus pour voir l'itinéraire).
     * Donne un poids supplémentaire à cette ligne afin qu'elle reflète la préférence active de l'utilisateur.
     */
    fun recordLineInteraction(departure: DepartureComparison) {
        val lineKey = normalizeLineKey(departure.lineRef.ifBlank { departure.lineName })
        if (lineKey.isBlank()) return
        synchronized(lock) {
            val cal = nowProvider()
            val year = cal.get(Calendar.YEAR)
            val store = getOrLoadStoreLocked()
            compactElapsedYearsLocked(store, year, cal.timeInMillis)

            val current = store.detailedYears[year] ?: CurrentYearDetailedStats(year = year)
            val updatedLines = current.lineCounts.toMutableMap()
            incrementLineEntry(updatedLines, departure, weight = 2)

            store.detailedYears[year] = current.copy(lineCounts = updatedLines)
            persistStoreLocked(store)
        }
    }

    /**
     * Enregistre les passages observés à un arrêt :
     * - Lignes observées (dédupliquées sur une fenêtre de 10 min par couple arrêt+ligne)
     * - Retards temps réel : ajoute les retards (+min), retire les avances (-min), met à jour le retard max.
     *   Dédupliqué par passage unique du jour pour éviter tout double-comptage sur les rafraîchissements auto.
     */
    fun recordDeparturesObserved(stop: GtfsStop, departures: List<DepartureComparison>) {
        if (departures.isEmpty()) return
        synchronized(lock) {
            val cal = nowProvider()
            val year = cal.get(Calendar.YEAR)
            val nowMs = cal.timeInMillis
            val dateKey = "${year}-${cal.get(Calendar.DAY_OF_YEAR)}"
            val stopKey = canonicalStopKey(stop.stopName, stop.stopId)

            val store = getOrLoadStoreLocked()
            val compactedAny = compactElapsedYearsLocked(store, year, nowMs)

            val current = store.detailedYears[year] ?: CurrentYearDetailedStats(year = year)
            val updatedLines = current.lineCounts.toMutableMap()
            var maxDelay = current.maxDelayMinutes
            var cumulativeDelay = current.cumulativeDelayMinutes
            var delayObsCount = current.delayObservationsCount
            var delayedCount = current.delayedCount
            var onTimeCount = current.onTimeCount
            var earlyCount = current.earlyCount
            var changed = compactedAny

            for (dep in departures) {
                val lineKey = normalizeLineKey(dep.lineRef.ifBlank { dep.lineName })
                if (lineKey.isNotBlank()) {
                    val lineObsKey = "$stopKey|$lineKey"
                    val lastSeenAt = recentLineObservationMs[lineObsKey]
                    if (lastSeenAt == null || nowMs - lastSeenAt >= LINE_OBSERVATION_COOLDOWN_MS) {
                        recentLineObservationMs[lineObsKey] = nowMs
                        incrementLineEntry(updatedLines, dep, weight = 1)
                        changed = true
                    }
                }

                if (dep.isRealTime && !dep.isDelayIndeterminate) {
                    val aimedSlot = dep.aimedDepartureTimeFormatted.trim()
                        .ifBlank { dep.expectedDepartureTimeFormatted?.trim().orEmpty() }
                        .ifBlank { dep.id }
                    val normalizedDir = dep.destinationName.trim().lowercase(Locale.ROOT)
                    val passageKey = "$dateKey|$stopKey|$lineKey|$normalizedDir|$aimedSlot"
                    val previousDelay = observedPassageDelays[passageKey]
                    val newDelay = dep.delayMinutes

                    if (previousDelay == null) {
                        observedPassageDelays[passageKey] = newDelay
                        cumulativeDelay += newDelay
                        delayObsCount += 1
                        when {
                            newDelay > 0 -> delayedCount += 1
                            newDelay < 0 -> earlyCount += 1
                            else -> onTimeCount += 1
                        }
                        if (newDelay > maxDelay) {
                            maxDelay = newDelay
                        }
                        changed = true
                    } else if (previousDelay != newDelay) {
                        val delta = newDelay - previousDelay
                        observedPassageDelays[passageKey] = newDelay
                        cumulativeDelay += delta
                        if (newDelay > maxDelay) {
                            maxDelay = newDelay
                        }
                        changed = true
                    }
                }
            }

            if (changed) {
                store.detailedYears[year] = current.copy(
                    lineCounts = updatedLines,
                    maxDelayMinutes = maxDelay,
                    cumulativeDelayMinutes = cumulativeDelay,
                    delayObservationsCount = delayObsCount,
                    delayedCount = delayedCount,
                    onTimeCount = onTimeCount,
                    earlyCount = earlyCount
                )
                persistStoreLocked(store)
            }
        }
    }

    /**
     * Compacte automatiquement toutes les années passées (< année courante) présentes en brut
     * et supprime leurs compteurs bruts détaillés.
     */
    fun compactElapsedYearsIfNeeded(): Int {
        synchronized(lock) {
            val cal = nowProvider()
            val currentYear = cal.get(Calendar.YEAR)
            val store = getOrLoadStoreLocked()
            val elapsed = store.detailedYears.keys.filter { it < currentYear }
            if (elapsed.isEmpty()) return 0
            compactElapsedYearsLocked(store, currentYear, cal.timeInMillis)
            persistStoreLocked(store)
            return elapsed.size
        }
    }

    /**
     * Retourne la liste des années enregistrées (année en cours + années passées compactées),
     * triées de la plus récente à la plus ancienne.
     */
    fun getAvailableRecapYears(): List<YearlyRecapIndexItem> {
        synchronized(lock) {
            val cal = nowProvider()
            val currentYear = cal.get(Calendar.YEAR)
            val store = getOrLoadStoreLocked()
            if (compactElapsedYearsLocked(store, currentYear, cal.timeInMillis)) {
                persistStoreLocked(store)
            }

            val allYears = (store.detailedYears.keys + store.compactedYears.keys).distinct().sortedDescending()
            return allYears.mapNotNull { year ->
                val snapshot = when {
                    year < currentYear -> store.compactedYears[year]
                    else -> store.detailedYears[year]?.let { buildSnapshot(it, isCompacted = false, compactedAtMs = null) }
                        ?: store.compactedYears[year]
                } ?: return@mapNotNull null

                YearlyRecapIndexItem(
                    year = year,
                    totalOpenings = snapshot.totalOpenings,
                    favoriteStopName = snapshot.topStops.firstOrNull()?.stopName,
                    favoriteLine = snapshot.favoriteLine,
                    cumulativeDelayMinutes = snapshot.cumulativeDelayMinutes,
                    maxDelayMinutes = snapshot.maxDelayMinutes,
                    isCompacted = snapshot.isCompacted,
                    isCurrentYear = year == currentYear
                )
            }
        }
    }

    /**
     * Génère ou consulte le récapitulatif complet d'une année donnée.
     * Si l'année est révolue (< année courante) et encore en compteurs bruts, génère et sauvegarde
     * automatiquement son snapshot compacté puis supprime ses compteurs bruts détaillés.
     * Inclut la comparaison avec l'année (year - 1) uniquement si celle-ci existe.
     */
    fun getOrGenerateRecap(year: Int): YearlyRecapPresentation {
        synchronized(lock) {
            val cal = nowProvider()
            val currentYear = cal.get(Calendar.YEAR)
            val store = getOrLoadStoreLocked()

            var mutated = compactElapsedYearsLocked(store, currentYear, cal.timeInMillis)

            // Si l'année demandée est révolue et encore présente en brut (cas de sécurité), la compacter maintenant
            if (year < currentYear && store.detailedYears.containsKey(year)) {
                val raw = store.detailedYears.remove(year)
                if (raw != null) {
                    store.compactedYears[year] = buildSnapshot(raw, isCompacted = true, compactedAtMs = cal.timeInMillis)
                    mutated = true
                }
            }

            if (mutated) {
                persistStoreLocked(store)
            }

            val snapshot = when {
                year < currentYear -> store.compactedYears[year]
                    ?: emptySnapshot(year = year, isCompacted = true)
                else -> store.detailedYears[year]?.let {
                    buildSnapshot(it, isCompacted = false, compactedAtMs = null)
                } ?: store.compactedYears[year] ?: emptySnapshot(year = year, isCompacted = false)
            }

            val previousSnapshot = store.compactedYears[year - 1]
                ?: store.detailedYears[year - 1]?.let {
                    buildSnapshot(it, isCompacted = false, compactedAtMs = null)
                }

            val comparison = previousSnapshot?.takeIf { hasAnyActivity(it) }?.let { prev ->
                buildComparisonSummary(previous = prev, current = snapshot)
            }

            return YearlyRecapPresentation(
                snapshot = snapshot,
                comparison = comparison,
                isCurrentYear = year == currentYear
            )
        }
    }

    /**
     * Accès direct aux statistiques détaillées brutes d'une année (utile pour tests & diagnostics).
     */
    internal fun getDetailedStatsForYear(year: Int): CurrentYearDetailedStats? {
        synchronized(lock) {
            return getOrLoadStoreLocked().detailedYears[year]
        }
    }

    /**
     * Accès direct au snapshot compacté d'une année (utile pour tests & diagnostics).
     */
    internal fun getCompactedSnapshotForYear(year: Int): YearlyRecapSnapshot? {
        synchronized(lock) {
            return getOrLoadStoreLocked().compactedYears[year]
        }
    }

    /**
     * Injection de statistiques brutes pour une année spécifique (utile uniquement pour les tests).
     */
    internal fun seedDetailedStatsForTesting(stats: CurrentYearDetailedStats) {
        synchronized(lock) {
            val store = getOrLoadStoreLocked()
            store.detailedYears[stats.year] = stats
            persistStoreLocked(store)
        }
    }

    private fun compactElapsedYearsLocked(
        store: StoreState,
        currentYear: Int,
        nowMs: Long
    ): Boolean {
        val elapsedYears = store.detailedYears.keys.filter { it < currentYear }.sorted()
        if (elapsedYears.isEmpty()) return false

        for (year in elapsedYears) {
            val raw = store.detailedYears.remove(year) ?: continue
            val existingCompacted = store.compactedYears[year]
            // Ne conserve que si des données existent (ou fusionne proprement si déjà compactée)
            if (existingCompacted == null || hasAnyDetailedActivity(raw)) {
                store.compactedYears[year] = buildSnapshot(
                    detailed = raw,
                    isCompacted = true,
                    compactedAtMs = nowMs
                )
            }
        }
        return true
    }

    private fun hasAnyDetailedActivity(stats: CurrentYearDetailedStats): Boolean {
        return stats.openingsCount > 0 ||
            stats.stopCounts.isNotEmpty() ||
            stats.lineCounts.isNotEmpty() ||
            stats.delayObservationsCount > 0
    }

    private fun hasAnyActivity(snapshot: YearlyRecapSnapshot): Boolean {
        return snapshot.totalOpenings > 0 ||
            snapshot.topStops.isNotEmpty() ||
            snapshot.favoriteLine != null ||
            snapshot.delayObservationsCount > 0
    }

    private fun buildSnapshot(
        detailed: CurrentYearDetailedStats,
        isCompacted: Boolean,
        compactedAtMs: Long?
    ): YearlyRecapSnapshot {
        val topStops = detailed.stopCounts.values
            .sortedWith(compareByDescending<StopStatEntry> { it.count }.thenBy { it.stopName })
            .take(3)
            .map { RankedStopStat(stopId = it.stopId, stopName = it.stopName, count = it.count) }

        val rankedLines = detailed.lineCounts.values
            .sortedWith(compareByDescending<LineStatEntry> { it.count }.thenBy { it.lineRef })
            .map {
                RankedLineStat(
                    lineRef = it.lineRef,
                    lineName = it.lineName,
                    colorHex = it.colorHex,
                    textColorHex = it.textColorHex,
                    iconUrl = it.iconUrl,
                    count = it.count
                )
            }

        val timeSlot = computeTimeSlotSummary(detailed.hourCounts, detailed.dayOfWeekCounts)
        val hourlyDistribution = (0..23).map { h -> detailed.hourCounts[h] ?: 0 }

        return YearlyRecapSnapshot(
            year = detailed.year,
            totalOpenings = detailed.openingsCount,
            favoriteTimeSlot = timeSlot,
            topStops = topStops,
            favoriteLine = rankedLines.firstOrNull(),
            topLines = rankedLines.take(3),
            maxDelayMinutes = detailed.maxDelayMinutes,
            cumulativeDelayMinutes = detailed.cumulativeDelayMinutes,
            delayObservationsCount = detailed.delayObservationsCount,
            delayedCount = detailed.delayedCount,
            onTimeCount = detailed.onTimeCount,
            earlyCount = detailed.earlyCount,
            hourlyDistribution = hourlyDistribution,
            isCompacted = isCompacted,
            compactedAtMs = compactedAtMs
        )
    }

    private fun emptySnapshot(year: Int, isCompacted: Boolean): YearlyRecapSnapshot {
        return YearlyRecapSnapshot(
            year = year,
            totalOpenings = 0,
            favoriteTimeSlot = DEFAULT_TIME_SLOT,
            topStops = emptyList(),
            favoriteLine = null,
            topLines = emptyList(),
            maxDelayMinutes = 0,
            cumulativeDelayMinutes = 0,
            delayObservationsCount = 0,
            delayedCount = 0,
            onTimeCount = 0,
            earlyCount = 0,
            hourlyDistribution = List(24) { 0 },
            isCompacted = isCompacted,
            compactedAtMs = null
        )
    }

    private fun buildComparisonSummary(
        previous: YearlyRecapSnapshot,
        current: YearlyRecapSnapshot
    ): YearComparisonSummary {
        val delta = current.totalOpenings - previous.totalOpenings
        val percent = if (previous.totalOpenings > 0) {
            kotlin.math.round((delta * 100.0) / previous.totalOpenings.toDouble()).toInt()
        } else {
            null
        }
        val prevStop = previous.topStops.firstOrNull()
        val currStop = current.topStops.firstOrNull()
        val stopChanged = prevStop != null && currStop != null &&
            !canonicalStopKey(prevStop.stopName, prevStop.stopId)
                .equals(canonicalStopKey(currStop.stopName, currStop.stopId), ignoreCase = true)

        val prevLine = previous.favoriteLine
        val currLine = current.favoriteLine
        val lineChanged = prevLine != null && currLine != null &&
            !normalizeLineKey(prevLine.lineRef)
                .equals(normalizeLineKey(currLine.lineRef), ignoreCase = true)

        return YearComparisonSummary(
            previousYear = previous.year,
            currentYear = current.year,
            previousOpenings = previous.totalOpenings,
            currentOpenings = current.totalOpenings,
            openingsDelta = delta,
            openingsPercentChange = percent,
            previousFavoriteStop = prevStop,
            currentFavoriteStop = currStop,
            stopChanged = stopChanged,
            previousFavoriteLine = prevLine,
            currentFavoriteLine = currLine,
            lineChanged = lineChanged,
            previousCumulativeDelayMinutes = previous.cumulativeDelayMinutes,
            currentCumulativeDelayMinutes = current.cumulativeDelayMinutes
        )
    }

    private fun computeTimeSlotSummary(
        hourCounts: Map<Int, Int>,
        dayOfWeekCounts: Map<Int, Int>
    ): TimeSlotSummary {
        if (hourCounts.isEmpty()) return DEFAULT_TIME_SLOT
        val bestHourEntry = hourCounts.entries
            .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
            .firstOrNull() ?: return DEFAULT_TIME_SLOT

        val peakHour = bestHourEntry.key.coerceIn(0, 23)
        val nextHour = (peakHour + 1) % 24
        val shortLabel = String.format(Locale.FRANCE, "%02dh – %02dh", peakHour, nextHour)
        val periodName = when (peakHour) {
            in 5..8 -> "Matin tôt"
            in 9..11 -> "Matinée"
            in 12..13 -> "Midi"
            in 14..16 -> "Après-midi"
            in 17..19 -> "Heure de pointe"
            in 20..23 -> "Soirée"
            else -> "Nuit"
        }

        val bestDay = dayOfWeekCounts.entries.maxByOrNull { it.value }?.key
        val peakDayLabel = when (bestDay) {
            Calendar.MONDAY -> "Le lundi"
            Calendar.TUESDAY -> "Le mardi"
            Calendar.WEDNESDAY -> "Le mercredi"
            Calendar.THURSDAY -> "Le jeudi"
            Calendar.FRIDAY -> "Le vendredi"
            Calendar.SATURDAY -> "Le samedi"
            Calendar.SUNDAY -> "Le dimanche"
            else -> null
        }

        return TimeSlotSummary(
            label = "$periodName ($shortLabel)",
            shortLabel = shortLabel,
            peakHour = peakHour,
            peakHourCount = bestHourEntry.value,
            peakDayLabel = peakDayLabel
        )
    }

    private fun incrementStopEntry(
        stopMap: MutableMap<String, StopStatEntry>,
        stop: GtfsStop
    ) {
        val formattedName = IdelisDisplayFormatter.formatLocationName(stop.stopName)
            .ifBlank { stop.stopName.trim() }
        val key = canonicalStopKey(formattedName, stop.stopId)
        val existing = stopMap[key]
        stopMap[key] = if (existing != null) {
            existing.copy(
                stopId = stop.stopId.ifBlank { existing.stopId },
                stopName = formattedName.ifBlank { existing.stopName },
                count = existing.count + 1
            )
        } else {
            StopStatEntry(
                stopKey = key,
                stopId = stop.stopId,
                stopName = formattedName,
                count = 1
            )
        }
    }

    private fun incrementLineEntry(
        lineMap: MutableMap<String, LineStatEntry>,
        departure: DepartureComparison,
        weight: Int
    ) {
        val rawRef = departure.lineRef.trim().ifBlank { departure.lineName.trim() }
        val key = normalizeLineKey(rawRef)
        if (key.isBlank()) return

        val displayRef = rawRef.uppercase(Locale.FRANCE)
        val formattedName = IdelisDisplayFormatter.formatLineLabel(displayRef)
        val colorHex = departure.routeColorHex.trim().removePrefix("#").ifBlank { defaultLineColorHex(key) }
        val textColorHex = departure.routeTextColorHex.trim().removePrefix("#").ifBlank {
            if (key == "F") "111111" else "FFFFFF"
        }
        val iconUrl = departure.iconUrl?.trim()?.takeIf { it.isNotBlank() }
            ?: IdelisRepository.resolveLineIconUrl(displayRef)

        val existing = lineMap[key]
        lineMap[key] = if (existing != null) {
            existing.copy(
                lineName = formattedName,
                colorHex = if (colorHex.isNotBlank()) colorHex else existing.colorHex,
                textColorHex = if (textColorHex.isNotBlank()) textColorHex else existing.textColorHex,
                iconUrl = iconUrl ?: existing.iconUrl,
                count = existing.count + weight
            )
        } else {
            LineStatEntry(
                lineRef = displayRef,
                lineName = formattedName,
                colorHex = colorHex,
                textColorHex = textColorHex,
                iconUrl = iconUrl,
                count = weight
            )
        }
    }

    private fun canonicalStopKey(rawStopName: String, fallbackStopId: String): String {
        val canonical = IdelisRepository.getCanonicalStopName(rawStopName)
            .ifBlank { rawStopName }
            .trim()
        if (canonical.isBlank()) return fallbackStopId.trim().lowercase(Locale.ROOT)
        val withoutAccents = Normalizer.normalize(canonical, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return withoutAccents
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifBlank { fallbackStopId.trim().lowercase(Locale.ROOT) }
    }

    private fun normalizeLineKey(rawLineRef: String): String {
        val clean = rawLineRef.trim().uppercase(Locale.ROOT)
            .removePrefix("LIGNE ")
            .removePrefix("CHRONOBUS ")
            .removePrefix("TEMPORIS ")
            .trim()
        return when {
            clean == "FEBUS" || clean == "FÉBUS" -> "F"
            clean == "COX" || clean == "COXITIS" || clean == "NAVETTE" || clean == "NCV" -> "COXI"
            com.example.data.remote.GtfsScheduleIndex.isOvaligneLineCode(clean) ->
                com.example.data.remote.GtfsScheduleIndex.OVALIGNE_LINE_CODE
            else -> clean
        }
    }

    private fun defaultLineColorHex(lineKey: String): String {
        return when (lineKey) {
            "F" -> "FFC107"
            "T1" -> "0288D1"
            "T2" -> "E64A19"
            "T3" -> "2E7D32"
            "T4" -> "8E24AA"
            "5" -> "0097A7"
            com.example.data.remote.GtfsScheduleIndex.OVALIGNE_LINE_CODE ->
                com.example.data.remote.GtfsScheduleIndex.OVALIGNE_COLOR_HEX
            else -> "8C935D"
        }
    }

    /**
     * Exporte l'intégralité des données du récap annuel (année en cours + années passées compactées)
     * pour inclusion dans la sauvegarde JSON de l'application.
     */
    fun exportBackupJsonObject(): JSONObject {
        synchronized(lock) {
            val cal = nowProvider()
            val currentYear = cal.get(Calendar.YEAR)
            val store = getOrLoadStoreLocked()
            if (compactElapsedYearsLocked(store, currentYear, cal.timeInMillis)) {
                persistStoreLocked(store)
            }
            return buildStoreJsonLocked(store)
        }
    }

    /**
     * Restaure les données du récap annuel depuis un objet JSON issu d'une sauvegarde.
     */
    fun importBackupJsonObject(recapObj: JSONObject): Boolean {
        synchronized(lock) {
            val parsed = parseStoreJsonLocked(recapObj)
            val cal = nowProvider()
            val currentYear = cal.get(Calendar.YEAR)
            compactElapsedYearsLocked(parsed, currentYear, cal.timeInMillis)
            cachedStore = parsed
            observedPassageDelays.clear()
            recentLineObservationMs.clear()
            persistStoreLocked(parsed)
            return parsed.detailedYears.isNotEmpty() || parsed.compactedYears.isNotEmpty()
        }
    }

    private fun getOrLoadStoreLocked(): StoreState {
        cachedStore?.let { return it }
        val loaded = readStoreFromDiskLocked()
        cachedStore = loaded
        return loaded
    }

    private fun readStoreFromDiskLocked(): StoreState {
        if (!statsFile.exists() || statsFile.length() == 0L) {
            return StoreState()
        }
        return try {
            val root = JSONObject(statsFile.readText(Charsets.UTF_8))
            parseStoreJsonLocked(root)
        } catch (e: Exception) {
            Log.w(TAG, "Erreur lecture stats annuelles : ${e.message}")
            StoreState()
        }
    }

    private fun parseStoreJsonLocked(root: JSONObject): StoreState {
        val detailedMap = linkedMapOf<Int, CurrentYearDetailedStats>()
        val compactedMap = linkedMapOf<Int, YearlyRecapSnapshot>()

        val detailedObj = root.optJSONObject("detailedYears")
        if (detailedObj != null) {
            val keys = detailedObj.keys()
            while (keys.hasNext()) {
                val yearKey = keys.next()
                val yearInt = yearKey.toIntOrNull() ?: continue
                val obj = detailedObj.optJSONObject(yearKey) ?: continue
                detailedMap[yearInt] = parseDetailedStats(yearInt, obj)
            }
        }

        val compactedObj = root.optJSONObject("compactedYears")
        if (compactedObj != null) {
            val keys = compactedObj.keys()
            while (keys.hasNext()) {
                val yearKey = keys.next()
                val yearInt = yearKey.toIntOrNull() ?: continue
                val obj = compactedObj.optJSONObject(yearKey) ?: continue
                compactedMap[yearInt] = parseCompactedSnapshot(yearInt, obj)
            }
        }

        return StoreState(detailedYears = detailedMap, compactedYears = compactedMap)
    }

    private fun buildStoreJsonLocked(store: StoreState): JSONObject {
        val detailedObj = JSONObject()
        for ((year, stats) in store.detailedYears) {
            detailedObj.put(year.toString(), serializeDetailedStats(stats))
        }

        val compactedObj = JSONObject()
        for ((year, snapshot) in store.compactedYears) {
            compactedObj.put(year.toString(), serializeCompactedSnapshot(snapshot))
        }

        return JSONObject().apply {
            put("version", SCHEMA_VERSION)
            put("updatedAtMs", System.currentTimeMillis())
            put("detailedYears", detailedObj)
            put("compactedYears", compactedObj)
        }
    }

    private fun persistStoreLocked(store: StoreState) {
        try {
            statsFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val root = buildStoreJsonLocked(store)

            val tmp = File(statsFile.parentFile, "${statsFile.name}.tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(statsFile)) {
                statsFile.writeText(root.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Erreur sauvegarde stats annuelles : ${e.message}")
        }
    }

    private fun serializeDetailedStats(stats: CurrentYearDetailedStats): JSONObject {
        val stopsArr = JSONArray()
        for (entry in stats.stopCounts.values) {
            stopsArr.put(JSONObject().apply {
                put("stopKey", entry.stopKey)
                put("stopId", entry.stopId)
                put("stopName", entry.stopName)
                put("count", entry.count)
            })
        }

        val linesArr = JSONArray()
        for (entry in stats.lineCounts.values) {
            linesArr.put(JSONObject().apply {
                put("lineRef", entry.lineRef)
                put("lineName", entry.lineName)
                put("colorHex", entry.colorHex)
                put("textColorHex", entry.textColorHex)
                if (!entry.iconUrl.isNullOrBlank()) {
                    put("iconUrl", entry.iconUrl)
                }
                put("count", entry.count)
            })
        }

        val hoursObj = JSONObject()
        for ((h, c) in stats.hourCounts) {
            hoursObj.put(h.toString(), c)
        }

        val daysObj = JSONObject()
        for ((d, c) in stats.dayOfWeekCounts) {
            daysObj.put(d.toString(), c)
        }

        return JSONObject().apply {
            put("year", stats.year)
            put("openingsCount", stats.openingsCount)
            put("stopCounts", stopsArr)
            put("lineCounts", linesArr)
            put("hourCounts", hoursObj)
            put("dayOfWeekCounts", daysObj)
            put("maxDelayMinutes", stats.maxDelayMinutes)
            put("cumulativeDelayMinutes", stats.cumulativeDelayMinutes)
            put("delayObservationsCount", stats.delayObservationsCount)
            put("delayedCount", stats.delayedCount)
            put("onTimeCount", stats.onTimeCount)
            put("earlyCount", stats.earlyCount)
        }
    }

    private fun parseDetailedStats(year: Int, obj: JSONObject): CurrentYearDetailedStats {
        val stopsMap = linkedMapOf<String, StopStatEntry>()
        val stopsArr = obj.optJSONArray("stopCounts")
        if (stopsArr != null) {
            for (i in 0 until stopsArr.length()) {
                val item = stopsArr.optJSONObject(i) ?: continue
                val key = item.optString("stopKey", "").trim()
                val stopId = item.optString("stopId", "").trim()
                val stopName = item.optString("stopName", "").trim()
                val count = item.optInt("count", 0)
                if (key.isNotBlank() && stopName.isNotBlank() && count > 0) {
                    stopsMap[key] = StopStatEntry(key, stopId, stopName, count)
                }
            }
        }

        val linesMap = linkedMapOf<String, LineStatEntry>()
        val linesArr = obj.optJSONArray("lineCounts")
        if (linesArr != null) {
            for (i in 0 until linesArr.length()) {
                val item = linesArr.optJSONObject(i) ?: continue
                val lineRef = item.optString("lineRef", "").trim()
                val lineName = item.optString("lineName", "").trim()
                val colorHex = item.optString("colorHex", "8C935D")
                val textColorHex = item.optString("textColorHex", "FFFFFF")
                val iconUrl = item.optString("iconUrl", "").takeIf { it.isNotBlank() }
                val count = item.optInt("count", 0)
                val key = normalizeLineKey(lineRef)
                if (key.isNotBlank() && count > 0) {
                    linesMap[key] = LineStatEntry(lineRef, lineName, colorHex, textColorHex, iconUrl, count)
                }
            }
        }

        val hoursMap = linkedMapOf<Int, Int>()
        val hoursObj = obj.optJSONObject("hourCounts")
        if (hoursObj != null) {
            val keys = hoursObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val h = k.toIntOrNull() ?: continue
                val c = hoursObj.optInt(k, 0)
                if (h in 0..23 && c > 0) hoursMap[h] = c
            }
        }

        val daysMap = linkedMapOf<Int, Int>()
        val daysObj = obj.optJSONObject("dayOfWeekCounts")
        if (daysObj != null) {
            val keys = daysObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val d = k.toIntOrNull() ?: continue
                val c = daysObj.optInt(k, 0)
                if (c > 0) daysMap[d] = c
            }
        }

        return CurrentYearDetailedStats(
            year = year,
            openingsCount = obj.optInt("openingsCount", 0),
            stopCounts = stopsMap,
            lineCounts = linesMap,
            hourCounts = hoursMap,
            dayOfWeekCounts = daysMap,
            maxDelayMinutes = obj.optInt("maxDelayMinutes", 0),
            cumulativeDelayMinutes = obj.optInt("cumulativeDelayMinutes", 0),
            delayObservationsCount = obj.optInt("delayObservationsCount", 0),
            delayedCount = obj.optInt("delayedCount", 0),
            onTimeCount = obj.optInt("onTimeCount", 0),
            earlyCount = obj.optInt("earlyCount", 0)
        )
    }

    private fun serializeCompactedSnapshot(snapshot: YearlyRecapSnapshot): JSONObject {
        val topStopsArr = JSONArray()
        for (stop in snapshot.topStops.take(3)) {
            topStopsArr.put(JSONObject().apply {
                put("stopId", stop.stopId)
                put("stopName", stop.stopName)
                put("count", stop.count)
            })
        }

        val topLinesArr = JSONArray()
        for (line in snapshot.topLines.take(3)) {
            topLinesArr.put(serializeRankedLine(line))
        }

        val hourlyArr = JSONArray()
        snapshot.hourlyDistribution.take(24).forEach { hourlyArr.put(it) }

        return JSONObject().apply {
            put("year", snapshot.year)
            put("totalOpenings", snapshot.totalOpenings)
            put("favoriteTimeSlot", JSONObject().apply {
                put("label", snapshot.favoriteTimeSlot.label)
                put("shortLabel", snapshot.favoriteTimeSlot.shortLabel)
                put("peakHour", snapshot.favoriteTimeSlot.peakHour)
                put("peakHourCount", snapshot.favoriteTimeSlot.peakHourCount)
                if (!snapshot.favoriteTimeSlot.peakDayLabel.isNullOrBlank()) {
                    put("peakDayLabel", snapshot.favoriteTimeSlot.peakDayLabel)
                }
            })
            put("topStops", topStopsArr)
            snapshot.favoriteLine?.let { put("favoriteLine", serializeRankedLine(it)) }
            put("topLines", topLinesArr)
            put("maxDelayMinutes", snapshot.maxDelayMinutes)
            put("cumulativeDelayMinutes", snapshot.cumulativeDelayMinutes)
            put("delayObservationsCount", snapshot.delayObservationsCount)
            put("delayedCount", snapshot.delayedCount)
            put("onTimeCount", snapshot.onTimeCount)
            put("earlyCount", snapshot.earlyCount)
            put("hourlyDistribution", hourlyArr)
            snapshot.compactedAtMs?.let { put("compactedAtMs", it) }
        }
    }

    private fun serializeRankedLine(line: RankedLineStat): JSONObject {
        return JSONObject().apply {
            put("lineRef", line.lineRef)
            put("lineName", line.lineName)
            put("colorHex", line.colorHex)
            put("textColorHex", line.textColorHex)
            if (!line.iconUrl.isNullOrBlank()) {
                put("iconUrl", line.iconUrl)
            }
            put("count", line.count)
        }
    }

    private fun parseCompactedSnapshot(year: Int, obj: JSONObject): YearlyRecapSnapshot {
        val tsObj = obj.optJSONObject("favoriteTimeSlot")
        val favoriteTimeSlot = if (tsObj != null) {
            TimeSlotSummary(
                label = tsObj.optString("label", DEFAULT_TIME_SLOT.label),
                shortLabel = tsObj.optString("shortLabel", DEFAULT_TIME_SLOT.shortLabel),
                peakHour = tsObj.optInt("peakHour", DEFAULT_TIME_SLOT.peakHour),
                peakHourCount = tsObj.optInt("peakHourCount", 0),
                peakDayLabel = tsObj.optString("peakDayLabel", "").takeIf { it.isNotBlank() }
            )
        } else {
            DEFAULT_TIME_SLOT
        }

        val topStops = buildList {
            val arr = obj.optJSONArray("topStops")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val name = item.optString("stopName", "").trim()
                    if (name.isNotBlank()) {
                        add(
                            RankedStopStat(
                                stopId = item.optString("stopId", "").trim(),
                                stopName = name,
                                count = item.optInt("count", 0)
                            )
                        )
                    }
                }
            }
        }

        val favoriteLine = obj.optJSONObject("favoriteLine")?.let { parseRankedLine(it) }
        val topLines = buildList {
            val arr = obj.optJSONArray("topLines")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    parseRankedLine(item)?.let { add(it) }
                }
            }
        }.ifEmpty { listOfNotNull(favoriteLine) }

        val hourly = MutableList(24) { 0 }
        val hArr = obj.optJSONArray("hourlyDistribution")
        if (hArr != null) {
            for (i in 0 until minOf(24, hArr.length())) {
                hourly[i] = hArr.optInt(i, 0)
            }
        }

        return YearlyRecapSnapshot(
            year = year,
            totalOpenings = obj.optInt("totalOpenings", 0),
            favoriteTimeSlot = favoriteTimeSlot,
            topStops = topStops,
            favoriteLine = favoriteLine,
            topLines = topLines,
            maxDelayMinutes = obj.optInt("maxDelayMinutes", 0),
            cumulativeDelayMinutes = obj.optInt("cumulativeDelayMinutes", 0),
            delayObservationsCount = obj.optInt("delayObservationsCount", 0),
            delayedCount = obj.optInt("delayedCount", 0),
            onTimeCount = obj.optInt("onTimeCount", 0),
            earlyCount = obj.optInt("earlyCount", 0),
            hourlyDistribution = hourly,
            isCompacted = true,
            compactedAtMs = obj.optLong("compactedAtMs", 0L).takeIf { it > 0L }
        )
    }

    private fun parseRankedLine(obj: JSONObject): RankedLineStat? {
        val ref = obj.optString("lineRef", "").trim()
        if (ref.isBlank()) return null
        return RankedLineStat(
            lineRef = ref,
            lineName = obj.optString("lineName", IdelisDisplayFormatter.formatLineLabel(ref)),
            colorHex = obj.optString("colorHex", "8C935D"),
            textColorHex = obj.optString("textColorHex", "FFFFFF"),
            iconUrl = obj.optString("iconUrl", "").takeIf { it.isNotBlank() },
            count = obj.optInt("count", 0)
        )
    }
}
