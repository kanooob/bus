package com.example.data.repository

import android.content.Context
import com.example.data.model.DepartureComparison
import com.example.data.model.RouteLineDetail
import com.example.data.model.RouteStopItem
import com.example.data.remote.GtfsScheduleIndex
import com.example.data.remote.IdelisWebScraperService
import com.example.data.remote.StopServing
import java.text.Normalizer
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Repository dédié à la gestion des itinéraires et de l'ordre complet des arrêts par ligne et par sens.
 * Priorités des sources :
 * 1. Séquence officielle `stop_sequence` extraite du GTFS Idelis (`GtfsScheduleIndex`) — tous les arrêts réels dans l'ordre exact.
 * 2. Référentiel officiel embarqué (`OFFICIAL_NETWORK_STOPS`) si le GTFS n'est pas encore indexé.
 * 3. Cache OpenData `StopServing` ordonné géographiquement vers le terminus en dernier recours.
 */
class RouteStopsRepository(
    private val context: Context? = null
) {

    companion object {
        private val QUAI_PAREN_SUFFIX_REGEX = Regex("""\s*\(Quai\s+[^)]+\)\s*$""", RegexOption.IGNORE_CASE)
        private val GENERIC_PAREN_SUFFIX_REGEX = Regex("""\s*\([^)]*\)\s*$""")
        private val QUAI_WORD_REGEX = Regex("""(?i)\bquai[s]?\s+[a-z0-9]+\b|\bquai[s]?\b""")
        private val COMBINING_MARKS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val NON_ALNUM_SPACE_REGEX = Regex("[^a-z0-9]+")
        private val CHRONOBUS_T_REGEX = Regex("""(?i)\bchronobus\s+(T\d+)\b""")

        private fun normalizeString(text: String): String {
            val lower = text.lowercase(Locale.ROOT)
            var hasNonAscii = false
            for (i in lower.indices) {
                if (lower[i].code >= 128) {
                    hasNonAscii = true
                    break
                }
            }
            if (!hasNonAscii) return lower.trim()
            val normalized = Normalizer.normalize(lower, Normalizer.Form.NFD)
            return COMBINING_MARKS_REGEX.replace(normalized, "").trim()
        }

        private fun stripQuaiSuffix(raw: String): String {
            return raw.replace(QUAI_PAREN_SUFFIX_REGEX, "").trim()
        }

        private val ABBREV_ST_REGEX = Regex("""\bst\b""")
        private val ABBREV_STE_REGEX = Regex("""\bste\b""")
        private val ABBREV_PL_REGEX = Regex("""\bpl\b""")
        private val ABBREV_BD_REGEX = Regex("""\bbd\b|\bboul\b""")
        private val ABBREV_AV_REGEX = Regex("""\bav\b""")
        private val ABBREV_RTE_REGEX = Regex("""\brte\b""")
        private val ABBREV_IMP_REGEX = Regex("""\bimp\b""")
        private val STOP_WORDS = setOf("de", "du", "des", "la", "le", "les", "au", "aux", "en")

        private fun normalizeForStopMatch(raw: String): String {
            val noParen = raw.replace(QUAI_PAREN_SUFFIX_REGEX, "")
            val noDiacritics = normalizeString(noParen)
            val withoutQuai = noDiacritics.replace(QUAI_WORD_REGEX, " ").replace(WHITESPACE_REGEX, " ").trim()
            val withoutCity = StopSearchMatcher.stripLeadingCommune(
                withoutQuai,
                IdelisRepository.getDynamicCommunes()
            )
            return withoutCity
                .replace("f. mitterrand", "mitterrand")
                .replace("f.mitterrand", "mitterrand")
                .replace("francois mitterrand", "mitterrand")
                .replace(NON_ALNUM_SPACE_REGEX, " ")
                .replace(ABBREV_ST_REGEX, "saint")
                .replace(ABBREV_STE_REGEX, "sainte")
                .replace(ABBREV_PL_REGEX, "place")
                .replace(ABBREV_BD_REGEX, "boulevard")
                .replace(ABBREV_AV_REGEX, "avenue")
                .replace(ABBREV_RTE_REGEX, "route")
                .replace(ABBREV_IMP_REGEX, "impasse")
                .replace(WHITESPACE_REGEX, " ")
                .trim()
        }

        // Base de secours embarquée des arrêts par ligne et par direction officielle du réseau Idelis
        private val OFFICIAL_NETWORK_STOPS: Map<String, Map<String, List<String>>> = mapOf(
            "F" to mapOf(
                "PAU Hôpital F. Mitterrand" to listOf(
                    "PAU Gare de Pau", "Barthou - Beaumont", "Place d'Espagne", "Pôle Bosquet",
                    "Les Halles - Despourrins", "Alliés - Alsace Lorraine", "Place du Foirail", "Saragosse",
                    "Tourasse - Cité Administrative", "Condorcet - Université", "Catherine de Bourbon",
                    "Boulevard de la Paix", "Buros - Le Hameau", "Cliniques", "PAU Hôpital F. Mitterrand"
                ),
                "PAU Gare de Pau" to listOf(
                    "PAU Hôpital F. Mitterrand", "Cliniques", "Buros - Le Hameau", "Boulevard de la Paix",
                    "Catherine de Bourbon", "Condorcet - Université", "Tourasse - Cité Administrative",
                    "Saragosse", "Place du Foirail", "Alliés - Alsace Lorraine", "Les Halles - Despourrins",
                    "Pôle Bosquet", "Place d'Espagne", "Barthou - Beaumont", "PAU Gare de Pau"
                )
            ),
            "T1" to mapOf(
                "PAU Cité Multimédia" to listOf(
                    "JURANÇON LP A. Campa", "Rives du Gave", "Croix du Prince", "Mairie de Billère",
                    "Route de Bayonne", "Place de Verdun", "Pôle Bosquet", "Les Halles - Despourrins",
                    "Tourasse", "Cité Judiciaire", "Catherine de Bourbon", "Chambre d'Agriculture", "PAU Cité Multimédia"
                ),
                "JURANÇON LP A. Campa" to listOf(
                    "PAU Cité Multimédia", "Chambre d'Agriculture", "Catherine de Bourbon", "Cité Judiciaire",
                    "Tourasse", "Les Halles - Despourrins", "Pôle Bosquet", "Place de Verdun", "Route de Bayonne",
                    "Mairie de Billère", "Croix du Prince", "Rives du Gave", "JURANÇON LP A. Campa"
                )
            ),
            "T2" to mapOf(
                "PAU Stades du Hameau" to listOf(
                    "LONS Perlic", "Mairie de Lons", "Médiathèque de Lons", "Hippodrome", "Béarn",
                    "Place de Verdun", "Pôle Bosquet", "Saint-Joseph", "Normandie", "Stade Nautique",
                    "Ousse des Bois", "PAU Stades du Hameau"
                ),
                "LONS Perlic" to listOf(
                    "PAU Stades du Hameau", "Ousse des Bois", "Stade Nautique", "Normandie", "Saint-Joseph",
                    "Pôle Bosquet", "Place de Verdun", "Béarn", "Hippodrome", "Médiathèque de Lons",
                    "Mairie de Lons", "LONS Perlic"
                )
            ),
            "T3" to mapOf(
                "PAU CST Jean Feger" to listOf(
                    "LESCAR Soleil", "Quartier Libre", "Mairie de Lescar", "Soleil Levant",
                    "Place de Verdun", "Pôle Bosquet", "Les Halles - Despourrins", "Faculté",
                    "Centre Hospitalier", "PAU CST Jean Feger"
                ),
                "LESCAR Soleil" to listOf(
                    "PAU CST Jean Feger", "Centre Hospitalier", "Faculté", "Les Halles - Despourrins",
                    "Pôle Bosquet", "Place de Verdun", "Soleil Levant", "Mairie de Lescar",
                    "Quartier Libre", "LESCAR Soleil"
                )
            ),
            "T4" to mapOf(
                "PAU CST Jean Feger" to listOf(
                    "LONS Perlic", "Lons Mairie", "Abbé Brémond", "Château d'Este", "Université",
                    "Catherine de Bourbon", "Hôpital François Mitterrand", "PAU CST Jean Feger"
                ),
                "LONS Perlic" to listOf(
                    "PAU CST Jean Feger", "Hôpital François Mitterrand", "Catherine de Bourbon", "Université",
                    "Château d'Este", "Abbé Brémond", "Lons Mairie", "LONS Perlic"
                )
            ),
            "5" to mapOf(
                "MAZERES-LEZONS L'Arriou" to listOf(
                    "Place de Verdun", "Pôle Bosquet", "Gare de Pau", "Gare de Croix du Prince",
                    "Bizanos", "MAZERES-LEZONS L'Arriou"
                ),
                "Place de Verdun" to listOf(
                    "MAZERES-LEZONS L'Arriou", "Bizanos", "Gare de Croix du Prince", "Gare de Pau",
                    "Pôle Bosquet", "Place de Verdun"
                )
            ),
            "6" to mapOf(
                "BIZANOS Laurets" to listOf(
                    "Pôle Bosquet", "Pl. du Foirail", "Abbé Brémond", "Mairie de Bizanos", "BIZANOS Laurets"
                ),
                "PAU Pôle Bosquet" to listOf(
                    "BIZANOS Laurets", "Mairie de Bizanos", "Abbé Brémond", "Pl. du Foirail", "Pôle Bosquet"
                )
            ),
            "7" to mapOf(
                "ARTIGUELOUTAN Salle des Fêtes" to listOf(
                    "LESCAR Soleil", "Mairie de Lescar", "218ème RI", "Place de Verdun",
                    "Pôle Bosquet", "Ousse", "ARTIGUELOUTAN Salle des Fêtes"
                ),
                "LESCAR Soleil" to listOf(
                    "ARTIGUELOUTAN Salle des Fêtes", "Ousse", "Pôle Bosquet", "Place de Verdun",
                    "218ème RI", "Mairie de Lescar", "LESCAR Soleil"
                )
            ),
            "8" to mapOf(
                "PAU Porte des Pyrénées" to listOf(
                    "BIZANOS", "Gare de Pau", "Pôle Bosquet", "Place de Verdun", "PAU Porte des Pyrénées"
                ),
                "BIZANOS" to listOf(
                    "PAU Porte des Pyrénées", "Place de Verdun", "Pôle Bosquet", "Gare de Pau", "BIZANOS"
                )
            ),
            "9" to mapOf(
                "MORLAÀS Communauté de Communes" to listOf(
                    "PAU Rives du Gave", "Gare de Pau", "Pôle Bosquet", "Université", "MORLAÀS Communauté de Communes"
                ),
                "PAU Rives du Gave" to listOf(
                    "MORLAÀS Communauté de Communes", "Université", "Pôle Bosquet", "Gare de Pau", "PAU Rives du Gave"
                )
            ),
            "10" to mapOf(
                "SERRES-CASTET Liben" to listOf(
                    "PAU Pôle Bosquet", "Université", "Catherine de Bourbon", "SERRES-CASTET Liben"
                ),
                "PAU Pôle Bosquet" to listOf(
                    "SERRES-CASTET Liben", "Catherine de Bourbon", "Université", "PAU Pôle Bosquet"
                )
            ),
            "11" to mapOf(
                "GAN Mairie" to listOf(
                    "BILLÈRE Château d'Este", "Place de Verdun", "Pôle Bosquet", "Jurançon", "GAN Mairie"
                ),
                "BILLÈRE Château d'Este" to listOf(
                    "GAN Mairie", "Jurançon", "Pôle Bosquet", "Place de Verdun", "BILLÈRE Château d'Este"
                )
            ),
            "12" to mapOf(
                "LESCAR Quartier Libre" to listOf(
                    "PAU Porte des Pyrénées", "Pôle Bosquet", "Université", "LESCAR Quartier Libre"
                ),
                "PAU Porte des Pyrénées" to listOf(
                    "LESCAR Quartier Libre", "Université", "Pôle Bosquet", "PAU Porte des Pyrénées"
                )
            ),
            "COXI" to mapOf(
                "Navette Centre Ville Gratuite" to listOf(
                    "Pôle Bosquet", "République", "Les Halles", "Foirail", "Place de Verdun",
                    "Gramont", "Clemenceau", "Barthou - Beaumont", "Pôle Bosquet"
                )
            ),
            "OVALIGNE" to mapOf(
                "Stade du Hameau (Circuit A)" to listOf(
                    "Facultés", "Saint-John Perse", "Catherine de Bourbon",
                    "PAU Cité Multimédia", "Maison des Associations", "PAU Stades du Hameau"
                ),
                "Facultés (Circuit A)" to listOf(
                    "PAU Stades du Hameau", "Maison des Associations", "PAU Cité Multimédia",
                    "Catherine de Bourbon", "Saint-John Perse", "Facultés"
                ),
                "Stade du Hameau (Circuit B)" to listOf(
                    "Place de Verdun", "Les Halles Médiathèque", "Pôle Bosquet",
                    "St Jammes", "PAU Stades du Hameau"
                ),
                "Place de Verdun (Circuit B)" to listOf(
                    "PAU Stades du Hameau", "St Jammes", "Pôle Bosquet",
                    "Les Halles Médiathèque", "Place de Verdun"
                )
            )
        )
    }

    /**
     * Génère la structure détaillée d'une ligne de bus avec l'ensemble de ses arrêts ordonnés
     * selon le sens de circulation du bus sélectionné.
     * Par défaut, 'isTerminusAtTop' est false : Début en haut, Terminus en bas.
     */
    fun getRouteDetail(
        departure: DepartureComparison,
        currentStopName: String,
        chosenDirection: String? = null,
        isTerminusAtTop: Boolean = false,
        isLoadingStops: Boolean = false
    ): RouteLineDetail {
        val cleanLineCode = cleanLineRef(departure.lineRef)
        val rawTargetDirection = chosenDirection?.takeIf { it.isNotBlank() } ?: departure.destinationName
        val cleanTargetDirection = stripQuaiSuffix(rawTargetDirection)
        val quaiLabel = IdelisWebScraperService.extractQuaiLabel(departure.destinationName)

        var availableDirections: List<String> = emptyList()
        var activeDirection = cleanTargetDirection
        var chronologicalStops: List<String> = emptyList()
        var matchedTripSchedule: MatchedTripSchedule? = null
        var arrivalShiftMinutes = 0

        val isOriginalDepartureDirection = chosenDirection.isNullOrBlank() ||
            directionMatchScore(cleanTargetDirection, stripQuaiSuffix(departure.destinationName)) >= 500
        val (targetMinutesOfDay, expectedMinutesOfDay) = resolveDepartureClockMinutes(departure)

        // 1. Priorité absolue : séquences officielles GTFS (stop_sequence complet + horaires du bon bus)
        val gtfsDirections = GtfsScheduleIndex.getRouteDirectionsForLine(cleanLineCode)
        if (gtfsDirections.isNotEmpty()) {
            val rankedDirs = rankGtfsDirections(
                targetDirection = cleanTargetDirection,
                currentStopName = currentStopName,
                directions = gtfsDirections
            )
            val bestDir = rankedDirs.firstOrNull()
            if (bestDir != null && bestDir.stopPatterns.isNotEmpty()) {
                val tripMatch = if (isOriginalDepartureDirection && targetMinutesOfDay != null) {
                    selectBestMatchingTrip(
                        compatibleDirections = rankedDirs,
                        currentStopName = currentStopName,
                        targetDirection = cleanTargetDirection,
                        targetMinutesOfDay = targetMinutesOfDay,
                        allowWideTolerance = departure.isDelayIndeterminate
                    )
                } else null

                val effectiveDir = tripMatch?.direction ?: bestDir
                val chosenPattern = tripMatch?.pattern ?: selectBestPatternForCurrentStop(
                    patterns = effectiveDir.stopPatterns,
                    currentStopName = currentStopName
                )
                if (chosenPattern.size >= 2) {
                    availableDirections = gtfsDirections.map { it.headsign }
                    activeDirection = effectiveDir.headsign
                    chronologicalStops = chosenPattern
                    if (tripMatch != null && tripMatch.pattern === chosenPattern) {
                        matchedTripSchedule = tripMatch
                        arrivalShiftMinutes = computeArrivalShiftMinutes(
                            departure = departure,
                            tripMatch = tripMatch,
                            expectedMinutesOfDay = expectedMinutesOfDay
                        )
                    }
                }
            }
        }

        // 2. Priorité 2 : référentiel complet OpenDataSoft (tous les arrêts réels par ligne/sens)
        //    avant les extraits statiques partiels (`OFFICIAL_NETWORK_STOPS`).
        // 3. Priorité 3 : référentiel officiel embarqué (repli si OpenData et GTFS absents ou partiels).
        if (chronologicalStops.isEmpty()) {
            val cacheDirections = dynamicDirectionsFromCache(cleanLineCode, currentStopName)
            val staticDirections = resolveStaticDirections(cleanLineCode)

            val (cacheDirName, cacheStops) = pickBestDirectionAndStops(
                directionsMap = cacheDirections,
                targetDirection = cleanTargetDirection,
                currentStopName = currentStopName
            )
            val (staticDirName, staticStops) = pickBestDirectionAndStops(
                directionsMap = staticDirections,
                targetDirection = cleanTargetDirection,
                currentStopName = currentStopName
            )

            val cacheHasCurrent = findBestMatchingStopIndex(cacheStops, currentStopName) >= 0
            val staticHasCurrent = findBestMatchingStopIndex(staticStops, currentStopName) >= 0
            val useCache = cacheStops.size >= 2 && (
                (cacheHasCurrent && !staticHasCurrent) ||
                    (cacheHasCurrent == staticHasCurrent && cacheStops.size >= staticStops.size)
                )
            val chosenMap = if (useCache) cacheDirections else staticDirections
            val chosenDir = if (useCache) cacheDirName else staticDirName
            val chosenStops = if (useCache) cacheStops else staticStops

            if (chosenStops.isNotEmpty()) {
                availableDirections = chosenMap.keys.toList()
                activeDirection = chosenDir.ifBlank { cleanTargetDirection }
                chronologicalStops = chosenStops
            }
        }

        // 4. Recherche exacte/floue de l'arrêt actuel dans l'ordre réel (sans jamais injecter à l'index 1)
        val currentIdx = matchedTripSchedule?.stopIndex ?: findBestMatchingStopIndex(chronologicalStops, currentStopName)

        val formattedLineLabel = when {
            cleanLineCode.equals("F", ignoreCase = true) -> "Fébus"
            cleanLineCode.equals("COXI", ignoreCase = true) -> "Coxitis"
            GtfsScheduleIndex.isOvaligneLineCode(cleanLineCode) -> GtfsScheduleIndex.OVALIGNE_DISPLAY_NAME
            cleanLineCode.startsWith("T", ignoreCase = true) &&
                cleanLineCode.length > 1 &&
                cleanLineCode.drop(1).all { it.isDigit() } ->
                "Temporis $cleanLineCode"
            cleanLineCode.startsWith("Ligne", ignoreCase = true) -> cleanLineCode
            cleanLineCode.isNotBlank() -> "Ligne $cleanLineCode"
            else -> departure.lineName.ifBlank { "Ligne de bus" }
        }

        val startStopName = chronologicalStops.firstOrNull() ?: ""
        val terminusStopName = chronologicalStops.lastOrNull()
            ?: cleanTargetDirection.ifBlank { activeDirection.ifBlank { formattedLineLabel } }
        val stopsRemaining = if (chronologicalStops.isNotEmpty() && currentIdx >= 0) {
            (chronologicalStops.lastIndex - currentIdx).coerceAtLeast(0)
        } else {
            null
        }

        // 5. Correspondances & communes par arrêt
        val servingsByStop = IdelisRepository.globalServingsByStopName
        val lineAliases = GtfsScheduleIndex.buildLineCodeAliases(cleanLineCode).toSet()
        val sameLineCache = HashMap<String, Boolean>()
        val isOvaligneLine = GtfsScheduleIndex.isOvaligneLineCode(cleanLineCode)
        val estimatedUpcomingMinutes: Map<Int, Int> = if (
            !isOvaligneLine &&
            matchedTripSchedule == null &&
            currentIdx >= 0 &&
            expectedMinutesOfDay != null &&
            currentIdx < chronologicalStops.lastIndex
        ) {
            estimateUpcomingArrivalMinutes(
                chronologicalStops = chronologicalStops,
                currentIdx = currentIdx,
                currentExpectedMinutes = expectedMinutesOfDay,
                lineAliases = lineAliases
            )
        } else {
            emptyMap()
        }

        // 6. Construction des RouteStopItem dans l'ordre chronologique officiel (1 = début .. N = terminus)
        val itemsInTravelOrder = chronologicalStops.mapIndexed { index, stopName ->
            val canon = IdelisRepository.getCanonicalStopName(stopName)
            val stopServings = servingsByStop[canon.lowercase(Locale.ROOT)]
            val connections = if (stopServings.isNullOrEmpty()) {
                emptyList()
            } else {
                val conns = HashSet<String>(stopServings.size)
                for (serving in stopServings) {
                    val conn = cleanLineRef(serving.lineRef).uppercase(Locale.ROOT)
                    if (conn.isNotBlank()) {
                        val isCurrentLine = sameLineCache.getOrPut(conn) {
                            GtfsScheduleIndex.buildLineCodeAliases(conn).any { it in lineAliases }
                        }
                        if (!isCurrentLine) {
                            conns.add(conn)
                        }
                    }
                }
                if (conns.isEmpty()) emptyList() else conns.sorted()
            }
            val commune = stopServings?.firstOrNull { !it.commune.isNullOrBlank() }?.commune

            val isCurrent = (index == currentIdx)
            val isPassed = (currentIdx >= 0 && index < currentIdx)
            var isExactTripArrival = false
            val arrivalFormatted: String? = when {
                isPassed -> null
                matchedTripSchedule != null && (currentIdx < 0 || index >= currentIdx) -> {
                    isExactTripArrival = true
                    if (isCurrent && expectedMinutesOfDay != null) {
                        GtfsScheduleIndex.formatMinutesOfDay(expectedMinutesOfDay)
                    } else {
                        val rawStopMin = if (isCurrent) {
                            matchedTripSchedule.trip.departureMinutes.getOrNull(index)?.takeIf { it >= 0 }
                                ?: matchedTripSchedule.trip.arrivalMinutes.getOrNull(index)?.takeIf { it >= 0 }
                        } else {
                            matchedTripSchedule.trip.arrivalMinutes.getOrNull(index)?.takeIf { it >= 0 }
                                ?: matchedTripSchedule.trip.departureMinutes.getOrNull(index)?.takeIf { it >= 0 }
                        }
                        rawStopMin?.let { GtfsScheduleIndex.formatMinutesOfDay(it + arrivalShiftMinutes) }
                    }
                }
                isCurrent && expectedMinutesOfDay != null -> {
                    GtfsScheduleIndex.formatMinutesOfDay(expectedMinutesOfDay)
                }
                index > currentIdx -> {
                    estimatedUpcomingMinutes[index]?.let { "~${GtfsScheduleIndex.formatMinutesOfDay(it)}" }
                }
                else -> null
            }

            RouteStopItem(
                stopName = stopName,
                canonicalName = canon,
                sequenceIndex = index + 1,
                isTerminus = (index == chronologicalStops.lastIndex),
                isStart = (index == 0),
                isCurrentStop = isCurrent,
                isPassedBeforeCurrent = isPassed,
                connectingLines = connections,
                commune = commune,
                arrivalTimeFormatted = arrivalFormatted,
                isArrivalRealTime = departure.isRealTime && isExactTripArrival && arrivalFormatted != null
            )
        }

        // 7. Début en haut et Terminus en bas par défaut
        val finalOrderedStops = if (isTerminusAtTop) {
            itemsInTravelOrder.asReversed()
        } else {
            itemsInTravelOrder
        }

        val sanitizedLineName = departure.lineName
            .replace(CHRONOBUS_T_REGEX, "Temporis $1")
            .ifBlank { formattedLineLabel }

        return RouteLineDetail(
            lineCode = cleanLineCode,
            lineLabel = formattedLineLabel,
            routeLongName = sanitizedLineName,
            colorHex = departure.routeColorHex,
            textColorHex = departure.routeTextColorHex,
            iconUrl = departure.iconUrl,
            availableDirections = availableDirections,
            selectedDirection = activeDirection,
            terminusName = terminusStopName,
            startName = startStopName,
            totalStopsCount = chronologicalStops.size,
            stops = finalOrderedStops,
            isTerminusAtTop = isTerminusAtTop,
            quaiLabel = quaiLabel,
            waitMinutes = departure.minutesUntilDeparture,
            aimedTimeFormatted = departure.aimedDepartureTimeFormatted.takeIf { it.isNotBlank() },
            expectedTimeFormatted = departure.expectedDepartureTimeFormatted?.takeIf { it.isNotBlank() },
            delayMinutes = departure.delayMinutes,
            departureStatus = departure.status,
            isRealTime = departure.isRealTime,
            isDelayIndeterminate = departure.isDelayIndeterminate,
            rawDelayMinutes = departure.rawDelayMinutes,
            stopsRemainingToTerminus = stopsRemaining,
            isLoadingStops = isLoadingStops && chronologicalStops.isEmpty()
        )
    }

    private data class MatchedTripSchedule(
        val direction: GtfsScheduleIndex.RouteDirectionStops,
        val trip: GtfsScheduleIndex.ScheduledTripTimes,
        val pattern: List<String>,
        val stopIndex: Int,
        val stopDepartureMinute: Int,
        val isRelativeAnchor: Boolean = false
    )

    private fun resolveDepartureClockMinutes(departure: DepartureComparison): Pair<Int?, Int?> {
        val aimedMin = GtfsScheduleIndex.parseTimeToMinutesOfDay(departure.aimedDepartureTimeFormatted)
        val expectedFromField = departure.expectedDepartureTimeFormatted
            ?.takeIf { it.contains(":") }
            ?.let { GtfsScheduleIndex.parseTimeToMinutesOfDay(it) }
        val expectedMin = expectedFromField ?: run {
            val cal = java.util.Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ).apply {
                add(java.util.Calendar.MINUTE, departure.minutesUntilDeparture.toInt())
            }
            cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        }
        val matchTarget = if (!departure.isDelayIndeterminate && aimedMin != null) {
            aimedMin
        } else {
            expectedMin
        }
        return matchTarget to expectedMin
    }

    private fun computeArrivalShiftMinutes(
        departure: DepartureComparison,
        tripMatch: MatchedTripSchedule,
        expectedMinutesOfDay: Int?
    ): Int {
        if (tripMatch.isRelativeAnchor) {
            val expMod = expectedMinutesOfDay ?: return 0
            return (expMod % 1440) - (tripMatch.stopDepartureMinute % 1440)
        }
        if (!departure.isRealTime) return 0
        if (!departure.isDelayIndeterminate) return departure.delayMinutes
        if (expectedMinutesOfDay != null) {
            var delta = (expectedMinutesOfDay % 1440) - (tripMatch.stopDepartureMinute % 1440)
            if (delta > 720) delta -= 1440
            if (delta < -720) delta += 1440
            if (kotlin.math.abs(delta) <= 60) {
                return delta
            }
        }
        return departure.delayMinutes
    }

    private fun estimateUpcomingArrivalMinutes(
        chronologicalStops: List<String>,
        currentIdx: Int,
        currentExpectedMinutes: Int,
        lineAliases: Set<String>
    ): Map<Int, Int> {
        if (currentIdx !in 0 until chronologicalStops.lastIndex) return emptyMap()

        val servingsByStop = IdelisRepository.globalServingsByStopName
        val coordsByStopIndex = arrayOfNulls<Pair<Double, Double>>(chronologicalStops.size)
        val rawLineMatchCache = HashMap<String, Boolean>()
        var normalizedServingsByKey: Map<String, List<StopServing>>? = null
        for (i in currentIdx..chronologicalStops.lastIndex) {
            val stopName = chronologicalStops[i]
            val canonLower = IdelisRepository.getCanonicalStopName(stopName).lowercase(Locale.ROOT)
            val servings = servingsByStop[canonLower] ?: run {
                val targetNorm = normalizeForStopMatch(stopName)
                if (targetNorm.isBlank()) {
                    null
                } else {
                    val normMap = normalizedServingsByKey ?: run {
                        val built = HashMap<String, MutableList<StopServing>>(servingsByStop.size)
                        for ((key, list) in servingsByStop) {
                            val normKey = normalizeForStopMatch(key)
                            if (normKey.isNotBlank()) {
                                built.getOrPut(normKey) { ArrayList() }.addAll(list)
                            }
                        }
                        normalizedServingsByKey = built
                        built
                    }
                    normMap[targetNorm] ?: StopSearchMatcher.selectBestMatchingItem(
                        targetStopName = stopName,
                        items = servingsByStop.entries,
                        nameSelector = { it.key }
                    )?.value
                }
            } ?: continue
            var fallbackCoords: Pair<Double, Double>? = null
            for (s in servings) {
                if (s.lat == 0.0 || s.lon == 0.0) continue
                if (fallbackCoords == null) fallbackCoords = s.lat to s.lon
                val isLineMatch = rawLineMatchCache.getOrPut(s.lineRef) {
                    GtfsScheduleIndex.buildLineCodeAliases(s.lineRef).any { it in lineAliases }
                }
                if (isLineMatch) {
                    coordsByStopIndex[i] = s.lat to s.lon
                    break
                }
            }
            if (coordsByStopIndex[i] == null) {
                coordsByStopIndex[i] = fallbackCoords
            }
        }

        val estimates = HashMap<Int, Int>(chronologicalStops.size - currentIdx)
        var cumMinutes = currentExpectedMinutes.toDouble()
        for (i in (currentIdx + 1)..chronologicalStops.lastIndex) {
            val prevCoords = coordsByStopIndex[i - 1]
            val currCoords = coordsByStopIndex[i]
            val stepMinutes = if (prevCoords != null && currCoords != null) {
                val distMeters = haversineMeters(prevCoords.first, prevCoords.second, currCoords.first, currCoords.second)
                if (distMeters in 40.0..15000.0) {
                    (distMeters / 350.0 + 0.45).coerceIn(1.0, 12.0)
                } else {
                    2.0
                }
            } else {
                2.0
            }
            cumMinutes += stepMinutes
            estimates[i] = kotlin.math.round(cumMinutes).toInt()
        }
        return estimates
    }

    private fun selectBestMatchingTrip(
        compatibleDirections: List<GtfsScheduleIndex.RouteDirectionStops>,
        currentStopName: String,
        targetDirection: String,
        targetMinutesOfDay: Int,
        allowWideTolerance: Boolean
    ): MatchedTripSchedule? {
        if (compatibleDirections.isEmpty()) return null
        val maxAllowedDiff = if (allowWideTolerance) 60 else 45

        var bestTier1: MatchedTripSchedule? = null
        var bestTier1DirRank = Int.MAX_VALUE
        var bestTier1Active = false
        var bestTier1Diff = Int.MAX_VALUE
        var bestTier1NotAtTerminus = false
        var bestTier1DirScore = Int.MIN_VALUE
        var bestTier1PatternSize = -1

        var bestTier2: MatchedTripSchedule? = null
        var bestTier2DirRank = Int.MAX_VALUE
        var bestTier2Diff = Int.MAX_VALUE
        var bestTier2NotAtTerminus = false
        var bestTier2PatternSize = -1

        compatibleDirections.forEachIndexed { dirRank, dir ->
            if (dir.scheduledTrips.isEmpty()) return@forEachIndexed
            val stopIndexByPattern = HashMap<Int, Int>(dir.stopPatterns.size)
            val termScoreByPattern = HashMap<Int, Int>(dir.stopPatterns.size)

            for (trip in dir.scheduledTrips) {
                val pattern = dir.stopPatterns.getOrNull(trip.patternIndex) ?: continue
                val stopIdx = stopIndexByPattern.getOrPut(trip.patternIndex) {
                    findBestMatchingStopIndex(pattern, currentStopName)
                }
                if (stopIdx < 0) continue

                val tripDepMin = trip.departureMinutes.getOrNull(stopIdx)?.takeIf { it >= 0 }
                    ?: trip.arrivalMinutes.getOrNull(stopIdx)?.takeIf { it >= 0 }
                    ?: continue

                var diff = kotlin.math.abs((tripDepMin % 1440) - (targetMinutesOfDay % 1440))
                if (diff > 720) diff = 1440 - diff

                val notAtTerminus = stopIdx < pattern.lastIndex
                val termScore = termScoreByPattern.getOrPut(trip.patternIndex) {
                    pattern.lastOrNull()?.let { directionMatchScore(targetDirection, it) } ?: 0
                }

                if (diff <= maxAllowedDiff) {
                    val isBetter = when {
                        bestTier1 == null -> true
                        trip.isActive != bestTier1Active -> trip.isActive
                        notAtTerminus != bestTier1NotAtTerminus -> notAtTerminus
                        diff != bestTier1Diff -> diff < bestTier1Diff
                        dirRank != bestTier1DirRank -> dirRank < bestTier1DirRank
                        termScore != bestTier1DirScore -> termScore > bestTier1DirScore
                        else -> pattern.size > bestTier1PatternSize
                    }
                    if (isBetter) {
                        bestTier1 = MatchedTripSchedule(
                            direction = dir,
                            trip = trip,
                            pattern = pattern,
                            stopIndex = stopIdx,
                            stopDepartureMinute = tripDepMin,
                            isRelativeAnchor = false
                        )
                        bestTier1DirRank = dirRank
                        bestTier1Active = trip.isActive
                        bestTier1Diff = diff
                        bestTier1NotAtTerminus = notAtTerminus
                        bestTier1DirScore = termScore
                        bestTier1PatternSize = pattern.size
                    }
                } else {
                    // Repli relatif : si aucun trajet n'est à <= 60 min (horaire décalé/tardif/ancien GTFS),
                    // conserver les temps de trajet inter-arrêts du meilleur trajet compatible.
                    val hasUpcomingTimedStops = (stopIdx + 1..pattern.lastIndex).any { idx ->
                        (trip.arrivalMinutes.getOrNull(idx) ?: -1) >= 0 ||
                            (trip.departureMinutes.getOrNull(idx) ?: -1) >= 0
                    }
                    if (hasUpcomingTimedStops) {
                        val isBetterFallback = when {
                            bestTier2 == null -> true
                            dirRank != bestTier2DirRank -> dirRank < bestTier2DirRank
                            notAtTerminus != bestTier2NotAtTerminus -> notAtTerminus
                            diff != bestTier2Diff -> diff < bestTier2Diff
                            else -> pattern.size > bestTier2PatternSize
                        }
                        if (isBetterFallback) {
                            bestTier2 = MatchedTripSchedule(
                                direction = dir,
                                trip = trip,
                                pattern = pattern,
                                stopIndex = stopIdx,
                                stopDepartureMinute = tripDepMin,
                                isRelativeAnchor = true
                            )
                            bestTier2DirRank = dirRank
                            bestTier2Diff = diff
                            bestTier2NotAtTerminus = notAtTerminus
                            bestTier2PatternSize = pattern.size
                        }
                    }
                }
            }
        }
        return bestTier1 ?: bestTier2
    }

    private fun resolveStaticDirections(cleanLineCode: String): Map<String, List<String>> {
        val aliases = GtfsScheduleIndex.buildLineCodeAliases(cleanLineCode)
        for (alias in aliases) {
            OFFICIAL_NETWORK_STOPS[alias]?.let { return it }
            OFFICIAL_NETWORK_STOPS.entries.firstOrNull { it.key.equals(alias, ignoreCase = true) }?.value?.let {
                return it
            }
        }
        return emptyMap()
    }

    private fun pickBestDirectionAndStops(
        directionsMap: Map<String, List<String>>,
        targetDirection: String,
        currentStopName: String
    ): Pair<String, List<String>> {
        if (directionsMap.isEmpty()) return "" to emptyList()
        if (targetDirection.isNotBlank()) {
            directionsMap.entries.firstOrNull { it.key.equals(targetDirection, ignoreCase = true) }?.let {
                if (it.value.isNotEmpty()) return it.key to it.value
            }
            val bestEntry = directionsMap.entries.maxByOrNull { (dir, stops) ->
                val dirScore = directionMatchScore(targetDirection, dir) * 100
                val termScore = stops.lastOrNull()?.let { directionMatchScore(targetDirection, it) * 90 } ?: 0
                val currentBonus = if (findBestMatchingStopIndex(stops, currentStopName) >= 0) 40 else 0
                maxOf(dirScore, termScore) + currentBonus + stops.size.coerceAtMost(39)
            }
            if (bestEntry != null && bestEntry.value.isNotEmpty()) {
                return bestEntry.key to bestEntry.value
            }
        }
        val withCurrent = directionsMap.entries.firstOrNull { (_, stops) ->
            findBestMatchingStopIndex(stops, currentStopName) >= 0 && stops.isNotEmpty()
        }
        val fallback = withCurrent ?: directionsMap.entries.maxByOrNull { it.value.size }
        return if (fallback != null) fallback.key to fallback.value else "" to emptyList()
    }

    private fun rankGtfsDirections(
        targetDirection: String,
        currentStopName: String,
        directions: List<GtfsScheduleIndex.RouteDirectionStops>
    ): List<GtfsScheduleIndex.RouteDirectionStops> {
        if (directions.isEmpty()) return emptyList()
        if (targetDirection.isBlank()) {
            val (withCurrent, withoutCurrent) = directions.partition { dir ->
                dir.stopPatterns.any { findBestMatchingStopIndex(it, currentStopName) >= 0 }
            }
            return withCurrent + withoutCurrent
        }

        data class ScoredDir(
            val dir: GtfsScheduleIndex.RouteDirectionStops,
            val dirScore: Int,
            val totalScore: Int
        )

        val scored = directions.map { dir ->
            val headsignScore = directionMatchScore(targetDirection, dir.headsign)
            val terminusScore = dir.stopPatterns.firstOrNull()?.lastOrNull()?.let { term ->
                directionMatchScore(targetDirection, term)
            } ?: 0
            val containsCurrentBonus = if (dir.stopPatterns.any { findBestMatchingStopIndex(it, currentStopName) >= 0 }) 50 else 0
            val bestDirScore = maxOf(headsignScore, terminusScore)
            // Le score de direction prime largement sur le bonus d'arrêt courant pour ne jamais inverser de sens
            val total = bestDirScore * 100 + containsCurrentBonus + (dir.stopPatterns.firstOrNull()?.size ?: 0).coerceAtMost(99)
            ScoredDir(dir, bestDirScore, total)
        }.sortedByDescending { it.totalScore }

        val topDirScore = scored.first().dirScore
        return scored.filterIndexed { index, item ->
            index == 0 ||
                (topDirScore >= 500 && item.dirScore >= 500) ||
                (topDirScore >= 200 && item.dirScore >= topDirScore - 150)
        }.map { it.dir }
    }

    private fun selectBestPatternForCurrentStop(
        patterns: List<List<String>>,
        currentStopName: String
    ): List<String> {
        if (patterns.isEmpty()) return emptyList()
        val withCurrent = patterns.filter { findBestMatchingStopIndex(it, currentStopName) >= 0 }
        return if (withCurrent.isNotEmpty()) {
            withCurrent.maxByOrNull { it.size } ?: patterns.first()
        } else {
            patterns.maxByOrNull { it.size } ?: patterns.first()
        }
    }

    private fun findBestMatchingStopIndex(stops: List<String>, targetStopName: String): Int {
        if (stops.isEmpty() || targetStopName.isBlank()) return -1

        val targetCanon = IdelisRepository.getCanonicalStopName(targetStopName)
        val targetCanonNorm = normalizeString(targetCanon)
        val targetKey = GtfsScheduleIndex.normalizeStopKey(targetStopName)
        val targetMatchNorm = normalizeForStopMatch(targetStopName)
        val targetTokens = targetMatchNorm.split(' ').filter { it.length >= 2 && it !in STOP_WORDS }.toSet()

        // 1. Correspondance canonique directe
        stops.indexOfFirst { stop ->
            val canon = IdelisRepository.getCanonicalStopName(stop)
            canon.equals(targetCanon, ignoreCase = true) ||
                normalizeString(canon) == targetCanonNorm
        }.takeIf { it >= 0 }?.let { return it }

        // 2. Correspondance par clé GTFS normalisée (sans quai ni commune)
        if (targetKey.isNotBlank()) {
            stops.indexOfFirst { stop ->
                GtfsScheduleIndex.normalizeStopKey(stop) == targetKey
            }.takeIf { it >= 0 }?.let { return it }
        }

        // 3. Correspondance souple par inclusion ou recouvrement lexical
        var bestIdx = -1
        var bestScore = 0
        for ((index, stop) in stops.withIndex()) {
            val stopNorm = normalizeForStopMatch(stop)
            if (stopNorm.isBlank()) continue
            val score = when {
                stopNorm == targetMatchNorm -> 1000
                targetMatchNorm.length >= 4 && (stopNorm.contains(targetMatchNorm) || targetMatchNorm.contains(stopNorm)) ->
                    500 + minOf(stopNorm.length, targetMatchNorm.length)
                targetTokens.isNotEmpty() -> {
                    val stopTokens = stopNorm.split(' ').filter { it.length >= 2 && it !in STOP_WORDS }.toSet()
                    val overlap = targetTokens.intersect(stopTokens).size
                    if (overlap > 0 && (overlap == targetTokens.size || overlap == stopTokens.size || overlap >= 2)) {
                        overlap * 100 - kotlin.math.abs(stopTokens.size - targetTokens.size)
                    } else {
                        0
                    }
                }
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                bestIdx = index
            }
        }
        return if (bestScore > 0) bestIdx else -1
    }

    private fun matchesLineCode(candidateLine: String, targetCleanCode: String): Boolean {
        val targetAliases = GtfsScheduleIndex.buildLineCodeAliases(targetCleanCode)
        if (targetAliases.isEmpty()) return false
        val targetSet = targetAliases.toSet()
        return GtfsScheduleIndex.buildLineCodeAliases(candidateLine).any { it in targetSet }
    }

    private fun dynamicDirectionsFromCache(
        lineCode: String,
        currentStopName: String = ""
    ): Map<String, List<String>> {
        val cache = IdelisRepository.globalDownloadedStopsCache
        if (cache.isEmpty()) return emptyMap()

        val lineServings = cache.filter { matchesLineCode(it.lineRef, lineCode) }
        if (lineServings.isEmpty()) return emptyMap()

        // Regrouper par sens normalisé pour fusionner d'éventuelles variations mineures d'intitulé
        // (pour Ovaligne, préserver la variante éventuelle A/B afin de ne pas fusionner deux circuits vers le stade)
        val isOvaligne = GtfsScheduleIndex.isOvaligneLineCode(lineCode)
        val grouped = lineServings.groupBy { s ->
            val cleanDir = stripQuaiSuffix(s.direction)
            val normDir = IdelisRepository.normalizeDirection(cleanDir).ifBlank { "sens_${s.sens}" }
            if (isOvaligne) {
                val rawVariant = GtfsScheduleIndex.buildLineCodeAliases(s.lineRef)
                    .firstOrNull { it.startsWith("OVALIGNE_") }
                    .orEmpty()
                if (rawVariant.isNotBlank()) "$rawVariant|$normDir" else "${normDir}|sens_${s.sens}"
            } else {
                normDir
            }
        }
        val result = LinkedHashMap<String, List<String>>()
        for ((_, servings) in grouped) {
            val displayDir = servings.map { stripQuaiSuffix(it.direction) }
                .firstOrNull { it.isNotBlank() }
                ?: "Direction ${servings.first().sens}"
            val orderedNames = orderServingsGeographicallyTowardTerminus(
                servings = servings,
                direction = displayDir,
                currentStopName = currentStopName
            )
            if (orderedNames.isNotEmpty()) {
                result[displayDir] = orderedNames
            }
        }
        return result
    }

    private fun orderServingsGeographicallyTowardTerminus(
        servings: List<StopServing>,
        direction: String,
        currentStopName: String = ""
    ): List<String> {
        data class UniqueStop(
            val displayName: String,
            val canonLower: String,
            val lat: Double,
            val lon: Double
        )

        val uniqueByCanon = LinkedHashMap<String, UniqueStop>()
        for (s in servings) {
            val canon = IdelisRepository.getCanonicalStopName(s.stopName)
            val key = canon.lowercase(Locale.ROOT)
            val existing = uniqueByCanon[key]
            val hasCoords = s.lat != 0.0 && s.lon != 0.0
            if (existing == null || ((existing.lat == 0.0 || existing.lon == 0.0) && hasCoords)) {
                uniqueByCanon[key] = UniqueStop(
                    displayName = if (s.stopName.contains("Quai", ignoreCase = true)) canon else s.stopName.trim(),
                    canonLower = key,
                    lat = s.lat,
                    lon = s.lon
                )
            }
        }

        val allUnique = uniqueByCanon.values.toList()
        if (allUnique.size <= 2) return allUnique.map { it.displayName }

        val withCoords = allUnique.filter { it.lat != 0.0 && it.lon != 0.0 }
        if (withCoords.size < 2) return allUnique.map { it.displayName }

        val cleanDir = stripQuaiSuffix(direction)
        val stopNamesWithCoords = withCoords.map { it.displayName }
        val terminusIdx = findBestMatchingStopIndex(stopNamesWithCoords, cleanDir)
        val terminusStop: UniqueStop = if (terminusIdx >= 0) {
            withCoords[terminusIdx]
        } else {
            // Si le libellé de direction ne correspond exactement à aucun nom d'arrêt,
            // identifier les deux extrémités géographiques de la ligne puis orienter vers le terminus.
            var endA = withCoords.first()
            var endB = withCoords.last()
            var maxDist = -1.0
            for (i in 0 until withCoords.size) {
                for (j in i + 1 until withCoords.size) {
                    val d = haversineMeters(withCoords[i].lat, withCoords[i].lon, withCoords[j].lat, withCoords[j].lon)
                    if (d > maxDist) {
                        maxDist = d
                        endA = withCoords[i]
                        endB = withCoords[j]
                    }
                }
            }
            val scoreA = directionMatchScore(cleanDir, endA.displayName)
            val scoreB = directionMatchScore(cleanDir, endB.displayName)
            when {
                scoreB > scoreA -> endB
                scoreA > scoreB -> endA
                currentStopName.isNotBlank() -> {
                    val curIdx = findBestMatchingStopIndex(stopNamesWithCoords, currentStopName)
                    if (curIdx >= 0) {
                        val cur = withCoords[curIdx]
                        val dToA = haversineMeters(cur.lat, cur.lon, endA.lat, endA.lon)
                        val dToB = haversineMeters(cur.lat, cur.lon, endB.lat, endB.lon)
                        if (dToB >= dToA) endB else endA
                    } else {
                        endB
                    }
                }
                else -> endB
            }
        }

        // Chaînage par plus proche voisin en remontant depuis le terminus
        val remaining = withCoords.toMutableList()
        val reversedChain = ArrayList<UniqueStop>(withCoords.size)
        var current: UniqueStop = terminusStop
        remaining.remove(current)
        reversedChain.add(current)

        while (remaining.isNotEmpty()) {
            val next = remaining.minByOrNull { candidate ->
                haversineMeters(current.lat, current.lon, candidate.lat, candidate.lon)
            } ?: break
            remaining.remove(next)
            reversedChain.add(next)
            current = next
        }

        val orderedGeo = reversedChain.asReversed().toMutableList()
        val withoutCoords = allUnique.filter { it.lat == 0.0 || it.lon == 0.0 }
        if (withoutCoords.isNotEmpty()) {
            val insertIdx = (orderedGeo.size - 1).coerceAtLeast(0)
            orderedGeo.addAll(insertIdx, withoutCoords)
        }
        return orderedGeo.map { it.displayName }
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return r * c
    }

    private fun directionMatchScore(target: String, candidate: String): Int {
        val cleanedTarget = target.replace(GENERIC_PAREN_SUFFIX_REGEX, "").trim().ifBlank { target }
        val normTarget = normalizeString(cleanedTarget)
        val normCand = normalizeString(candidate)
        if (normTarget.isBlank() || normCand.isBlank()) return 0

        if (normTarget == normCand) return 1000
        val idelisTarget = IdelisRepository.normalizeDirection(cleanedTarget)
        val idelisCand = IdelisRepository.normalizeDirection(candidate)
        if (idelisTarget.isNotBlank() && idelisTarget == idelisCand) return 950
        if (idelisTarget.length >= 4 && idelisCand.length >= 4 &&
            (idelisTarget.contains(idelisCand) || idelisCand.contains(idelisTarget))
        ) {
            return 750 + minOf(idelisTarget.length, idelisCand.length)
        }
        if (normTarget.contains(normCand) || normCand.contains(normTarget)) {
            return 650 + minOf(normTarget.length, normCand.length)
        }

        val targetWords = normalizeForStopMatch(cleanedTarget).split(' ').filter { it.length > 2 }.toSet()
        val candWords = normalizeForStopMatch(candidate).split(' ').filter { it.length > 2 }.toSet()
        if (targetWords.isEmpty() || candWords.isEmpty()) return 0
        val overlap = targetWords.intersect(candWords).size
        return overlap * 100 - kotlin.math.abs(targetWords.size - candWords.size)
    }

    private fun cleanLineRef(raw: String): String {
        val upper = raw.trim().uppercase(Locale.ROOT)
        if (upper.isBlank()) return ""
        val clean = upper
            .removePrefix("LIGNE ")
            .removePrefix("LIGNE_")
            .removePrefix("LIGNE-")
            .removePrefix("CHRONOBUS ")
            .removePrefix("CHRONOBUS_")
            .removePrefix("CHRONOBUS-")
            .removePrefix("TEMPORIS ")
            .removePrefix("TEMPORIS_")
            .removePrefix("TEMPORIS-")
            .removePrefix("PICTO ")
            .removePrefix("PICTO_")
            .removePrefix("PICTO-")
            .removePrefix("BUS ")
            .trim()
        val noL = clean.removePrefix("L").takeIf {
            clean.startsWith("L") && it.isNotBlank() && it.all { ch -> ch.isDigit() }
        } ?: clean
        return when {
            noL == "F" || noL == "FÉBUS" || noL == "FEBUS" -> "F"
            noL == "COXI" || noL == "COX" || noL == "COXITIS" || noL == "NAVETTE" || noL == "NCV" -> "COXI"
            GtfsScheduleIndex.isOvaligneLineCode(noL) -> GtfsScheduleIndex.OVALIGNE_LINE_CODE
            noL.all { it.isDigit() } -> noL.trimStart('0').ifEmpty { "0" }
            else -> noL
        }
    }
}
