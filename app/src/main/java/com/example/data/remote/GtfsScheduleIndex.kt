package com.example.data.remote

import android.util.Log
import com.example.data.model.GtfsCalendar
import com.example.data.model.GtfsCalendarDate
import com.example.data.model.GtfsTheoreticalDeparture
import com.example.data.model.IdelisPeriod
import com.example.data.repository.IdelisRepository
import com.example.data.repository.StopSearchMatcher
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.IdentityHashMap
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream

/**
 * Index en mémoire des horaires théoriques réels du GTFS Idelis filtrés pour la journée active
 * (Semaine scolaire Orange, Vacances Bleue, Samedi Grise, Dimanche/Férié Verte)
 * selon `calendar.txt` et `calendar_dates.txt` en heure Europe/Paris.
 */
object GtfsScheduleIndex {

    private const val TAG = "GtfsScheduleIndex"
    val PARIS_TZ: TimeZone = TimeZone.getTimeZone("Europe/Paris")
    val USEFUL_GTFS_FILES: Set<String> = setOf(
        "calendar.txt",
        "calendar_dates.txt",
        "routes.txt",
        "stops.txt",
        "trips.txt",
        "stop_times.txt"
    )

    private val COMBINING_MARKS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val QUAI_NUM_KEY_REGEX = Regex("""\bquai[s]?\s+[a-z0-9]+\b""")
    private val QUAI_WORD_KEY_REGEX = Regex("""\bquai[s]?\b""")
    private val NON_ALNUM_SPACE_REGEX = Regex("""[^a-z0-9]+""")
    private val QUAI_DISPLAY_NUM_REGEX = Regex("""(?i)\s+quai[s]?\s+[a-z0-9]+""")
    private val QUAI_DISPLAY_WORD_REGEX = Regex("""(?i)\s+quai[s]?""")

    data class ScheduledTripTimes(
        val tripId: String,
        val patternIndex: Int,
        val isActive: Boolean,
        val arrivalMinutes: IntArray,
        val departureMinutes: IntArray
    )

    data class RouteDirectionStops(
        val headsign: String,
        val stopPatterns: List<List<String>>,
        val scheduledTrips: List<ScheduledTripTimes> = emptyList()
    )

    data class Snapshot(
        val dateStr: String,
        val activePeriod: IdelisPeriod,
        val worksNotes: List<String>,
        val departuresByCanonicalStop: Map<String, List<GtfsTheoreticalDeparture>>,
        val departuresByNormalizedStop: Map<String, List<GtfsTheoreticalDeparture>>,
        val activeServiceIds: Set<String>,
        val routeDirectionsByLine: Map<String, List<RouteDirectionStops>> = emptyMap(),
        val routeColorsByLine: Map<String, Pair<String, String>> = emptyMap()
    )

    private data class RouteMeta(
        val shortName: String,
        val longName: String,
        val colorHex: String,
        val textColorHex: String
    )

    private data class StopMeta(
        val stopName: String,
        val displayStopName: String,
        val canonicalLower: String,
        val normalizedKey: String
    )

    private data class RawTrip(
        val tripId: String,
        val routeId: String,
        val serviceId: String,
        val headsign: String,
        val directionId: String
    )

    private data class TripMeta(
        val routeId: String,
        val serviceId: String,
        val headsign: String,
        val directionId: String,
        val isActive: Boolean,
        val collectRouteStops: Boolean
    )

    private data class TripStopPoint(
        val sequence: Int,
        val rowOrder: Int,
        val displayStopName: String,
        val canonicalLower: String,
        val arrMin: Int,
        val depMin: Int
    )

    internal fun parseTimeToMinutesOfDay(raw: String): Int? {
        val len = raw.length
        if (len == 0) return null
        var i = 0
        while (i < len && raw[i] <= ' ') i++
        if (i >= len) return null

        var h = 0
        var hDigits = 0
        while (i < len && raw[i] in '0'..'9') {
            h = h * 10 + (raw[i] - '0')
            hDigits++
            i++
        }
        if (hDigits == 0) return null
        while (i < len && raw[i] <= ' ') i++
        if (i >= len || raw[i] != ':') return null
        i++
        while (i < len && raw[i] <= ' ') i++

        var m = 0
        var mDigits = 0
        while (i < len && raw[i] in '0'..'9') {
            m = m * 10 + (raw[i] - '0')
            mDigits++
            i++
        }
        if (mDigits == 0 || m !in 0..59) return null
        return h * 60 + m
    }

    internal fun formatMinutesOfDay(totalMinutes: Int): String {
        val mod = ((totalMinutes % 1440) + 1440) % 1440
        return String.format(Locale.FRANCE, "%02d:%02d", mod / 60, mod % 60)
    }

    @Volatile
    var current: Snapshot? = null
        private set

    @Volatile
    private var cachedZipBytes: ByteArray? = null

    @Volatile
    private var zipBytesProvider: (() -> ByteArray?)? = null

    @Volatile
    private var snapshotRebuilder: ((Calendar) -> Snapshot?)? = null

    fun registerZipBytesProvider(provider: () -> ByteArray?) {
        zipBytesProvider = provider
    }

    fun registerSnapshotRebuilder(rebuilder: (Calendar) -> Snapshot?) {
        snapshotRebuilder = rebuilder
    }

    fun getCachedZipBytes(): ByteArray? = cachedZipBytes

    fun clearCachedZipBytes() {
        cachedZipBytes = null
    }

    internal fun resetForTesting() {
        current = null
        cachedZipBytes = null
        zipBytesProvider = null
        snapshotRebuilder = null
    }

    fun currentDateString(cal: Calendar = Calendar.getInstance(PARIS_TZ)): String {
        return SimpleDateFormat("yyyyMMdd", Locale.FRANCE).apply {
            timeZone = PARIS_TZ
        }.format(cal.time)
    }

    fun isFrenchPublicHoliday(cal: Calendar): Boolean {
        val month = cal.get(Calendar.MONTH) + 1 // 1..12
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val fixed = setOf(
            1 to 1,   // Jour de l'an
            5 to 1,   // Fête du Travail
            5 to 8,   // Victoire 1945
            7 to 14,  // Fête Nationale
            8 to 15,  // Assomption
            11 to 1,  // Toussaint
            11 to 11, // Armistice 1918
            12 to 25  // Noël
        )
        if ((month to day) in fixed) return true

        // Jours fériés mobiles basés sur Pâques (algorithme grégorien de Meeus/Jones/Butcher)
        val year = cal.get(Calendar.YEAR)
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val easterMonth = (h + l - 7 * m + 114) / 31 // 3 = mars, 4 = avril
        val easterDay = ((h + l - 7 * m + 114) % 31) + 1

        val easterCal = Calendar.getInstance(PARIS_TZ).apply {
            clear()
            set(year, easterMonth - 1, easterDay, 12, 0, 0)
        }
        val targetDayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val targetYear = cal.get(Calendar.YEAR)

        fun matchesOffset(daysAfterEaster: Int): Boolean {
            val probe = (easterCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, daysAfterEaster) }
            return probe.get(Calendar.YEAR) == targetYear && probe.get(Calendar.DAY_OF_YEAR) == targetDayOfYear
        }

        // Lundi de Pâques (+1), Ascension (+39), Lundi de Pentecôte (+50)
        return matchesOffset(1) || matchesOffset(39) || matchesOffset(50)
    }

    fun detectDefaultPeriod(cal: Calendar = Calendar.getInstance(PARIS_TZ)): IdelisPeriod {
        if (isFrenchPublicHoliday(cal)) return IdelisPeriod.VERTE
        return when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.SATURDAY -> IdelisPeriod.GRISE
            Calendar.SUNDAY -> IdelisPeriod.VERTE
            else -> IdelisPeriod.ORANGE
        }
    }

    fun normalizeStopKey(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        var hasNonAscii = false
        for (idx in lower.indices) {
            if (lower[idx].code >= 128) {
                hasNonAscii = true
                break
            }
        }
        val noDiacritics = if (hasNonAscii) {
            COMBINING_MARKS_REGEX.replace(Normalizer.normalize(lower, Normalizer.Form.NFD), "")
        } else {
            lower
        }
        return noDiacritics
            .replace(QUAI_NUM_KEY_REGEX, " ")
            .replace(QUAI_WORD_KEY_REGEX, " ")
            .replace(StopSearchMatcher.COMMUNE_PREFIX_REGEX, "")
            .replace(NON_ALNUM_SPACE_REGEX, " ")
            .trim()
    }

    fun updateFromZipBytes(
        bytes: ByteArray,
        targetCal: Calendar = Calendar.getInstance(PARIS_TZ)
    ): Snapshot? {
        if (bytes.isEmpty()) return null
        cachedZipBytes = bytes
        val snapshot = buildSnapshotFromZipBytes(bytes, targetCal)
        if (snapshot != null) {
            current = snapshot
        }
        return snapshot
    }

    fun updateFromExtractedDir(
        dir: File,
        targetCal: Calendar = Calendar.getInstance(PARIS_TZ)
    ): Snapshot? {
        if (!dir.exists() || !dir.isDirectory) return null
        val snapshot = buildSnapshotFromExtractedDir(dir, targetCal)
        if (snapshot != null) {
            current = snapshot
        }
        return snapshot
    }

    fun updateFromSnapshot(snapshot: Snapshot): Snapshot {
        current = snapshot
        return snapshot
    }

    fun getDeparturesForStop(
        stopName: String,
        poleName: String? = null,
        targetCal: Calendar = Calendar.getInstance(PARIS_TZ)
    ): List<GtfsTheoreticalDeparture> {
        val todayStr = currentDateString(targetCal)
        var snap = current
        if (snap != null && snap.dateStr != todayStr) {
            val rebuilt = runCatching { snapshotRebuilder?.invoke(targetCal) }.getOrNull()
            if (rebuilt != null) {
                snap = rebuilt
            } else {
                val raw = cachedZipBytes ?: runCatching { zipBytesProvider?.invoke() }.getOrNull()
                if (raw != null) {
                    val keepInMem = cachedZipBytes != null
                    snap = updateFromZipBytes(raw, targetCal)
                    if (!keepInMem) {
                        cachedZipBytes = null
                    }
                }
            }
        }
        snap ?: return emptyList()

        val candidates = buildList {
            if (!poleName.isNullOrBlank()) {
                add(IdelisRepository.getCanonicalStopName(poleName).lowercase(Locale.ROOT))
                add(poleName.trim().lowercase(Locale.ROOT))
            }
            add(IdelisRepository.getCanonicalStopName(stopName).lowercase(Locale.ROOT))
            add(stopName.trim().lowercase(Locale.ROOT))
        }.distinct()

        for (key in candidates) {
            val found = snap.departuresByCanonicalStop[key]
            if (!found.isNullOrEmpty()) return found
        }

        val normCandidates = buildList {
            if (!poleName.isNullOrBlank()) add(normalizeStopKey(poleName))
            add(normalizeStopKey(stopName))
        }.filter { it.isNotBlank() }.distinct()

        for (normKey in normCandidates) {
            val found = snap.departuresByNormalizedStop[normKey]
                ?: snap.departuresByCanonicalStop[normKey]
            if (!found.isNullOrEmpty()) return found
        }

        return emptyList()
    }

    const val OVALIGNE_LINE_CODE = "OVALIGNE"
    const val OVALIGNE_DISPLAY_NAME = "Ovaligne"
    const val OVALIGNE_COLOR_HEX = "005A2B"
    const val OVALIGNE_TEXT_COLOR_HEX = "FFFFFF"

    private val OVALIGNE_EXACT_ALIASES = setOf(
        "OVALIGNE", "OVALIG", "OVAL", "OVA", "OV"
    )
    private val OVALIGNE_VARIANT_REGEX = Regex("""^OVALIGNE[\s_-]*([AB])$""")

    private fun stripLinePrefixes(rawCode: String): String {
        return rawCode.trim().uppercase(Locale.ROOT)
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
    }

    fun isOvaligneLineCode(rawCode: String): Boolean {
        if (rawCode.isBlank()) return false
        val clean = stripLinePrefixes(rawCode)
            .removePrefix("NAVETTE ")
            .removePrefix("NAVETTE_")
            .removePrefix("NAVETTE-")
            .trim()
        return clean in OVALIGNE_EXACT_ALIASES || OVALIGNE_VARIANT_REGEX.matches(clean)
    }

    internal fun buildLineCodeAliases(rawCode: String): List<String> {
        val trimmed = rawCode.trim()
        if (trimmed.isBlank()) return emptyList()
        val upper = trimmed.uppercase(Locale.ROOT)
        val clean = stripLinePrefixes(trimmed)
        val cleanWithoutNavette = clean
            .removePrefix("NAVETTE ")
            .removePrefix("NAVETTE_")
            .removePrefix("NAVETTE-")
            .trim()
        return buildList {
            add(upper)
            if (clean.isNotBlank()) add(clean)
            if (cleanWithoutNavette.isNotBlank() && cleanWithoutNavette != clean) {
                add(cleanWithoutNavette)
            }
            val noLPrefix = clean.removePrefix("L").takeIf {
                clean.startsWith("L") && it.isNotBlank() && it.all { ch -> ch.isDigit() }
            }
            if (noLPrefix != null) add(noLPrefix)

            val numericPart = when {
                clean.all { it.isDigit() } -> clean
                noLPrefix != null -> noLPrefix
                else -> null
            }
            if (numericPart != null) {
                val strippedZeros = numericPart.trimStart('0').ifEmpty { "0" }
                add(strippedZeros)
                if (strippedZeros.length == 1) {
                    add("0$strippedZeros")
                }
            }
            when (clean) {
                "F", "FÉBUS", "FEBUS" -> {
                    add("F")
                    add("FÉBUS")
                    add("FEBUS")
                }
                "COXI", "COX", "COXITIS", "NAVETTE", "NCV" -> {
                    add("COXI")
                    add("COX")
                    add("COXITIS")
                    add("NAVETTE")
                    add("NCV")
                }
            }
            if (isOvaligneLineCode(clean)) {
                val variantMatch = OVALIGNE_VARIANT_REGEX.matchEntire(cleanWithoutNavette)
                if (variantMatch != null) {
                    val letter = variantMatch.groupValues[1]
                    add("OVALIGNE_$letter")
                    add("OVALIGNE $letter")
                }
                add(OVALIGNE_LINE_CODE)
                add("OVALIG")
                add("OVAL")
                add("OVA")
                add("OV")
            }
        }.filter { it.isNotBlank() }.distinct()
    }

    fun getRouteDirectionsForLine(lineCode: String): List<RouteDirectionStops> {
        val map = current?.routeDirectionsByLine ?: return emptyList()
        for (key in buildLineCodeAliases(lineCode)) {
            val found = map[key]
            if (!found.isNullOrEmpty()) return found
        }
        return emptyList()
    }

    fun getRouteColorsForLine(lineCode: String): Pair<String, String>? {
        val map = current?.routeColorsByLine ?: return null
        for (key in buildLineCodeAliases(lineCode)) {
            val found = map[key]
            if (found != null) return found
        }
        return null
    }

    private fun cleanStopNameForRouteDisplay(rawName: String): String {
        val trimmed = rawName.trim()
        if (trimmed.isBlank()) return trimmed
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.contains("bosquet") ||
            lower.contains("gare de pau") ||
            lower.contains("gare sncf") ||
            lower.contains("verdun") ||
            lower.contains("catherine de bourbon") ||
            lower.contains("universit") ||
            lower.contains("cité multimédia") ||
            lower.contains("cite multimedia") ||
            lower.contains("hôpital") ||
            lower.contains("hopital")
        ) {
            return IdelisRepository.getCanonicalStopName(trimmed)
        }
        val withoutQuai = trimmed
            .replace(QUAI_DISPLAY_NUM_REGEX, "")
            .replace(QUAI_DISPLAY_WORD_REGEX, "")
            .trim()
        return withoutQuai.ifBlank { trimmed }
    }

    internal fun buildSnapshotFromExtractedDir(
        dir: File,
        targetCal: Calendar = Calendar.getInstance(PARIS_TZ)
    ): Snapshot? {
        return try {
            if (!dir.exists() || !dir.isDirectory) return null

            fun findFile(name: String): File? {
                val direct = File(dir, name)
                if (direct.exists() && direct.isFile && direct.length() > 0L) return direct
                return null
            }

            fun <T> readGtfsFile(name: String, defaultValue: T, parser: (BufferedReader) -> T): T {
                val file = findFile(name) ?: return defaultValue
                return FileInputStream(file).use { fis ->
                    BufferedReader(InputStreamReader(fis, Charsets.UTF_8), 16 * 1024).use(parser)
                }
            }

            val calendars = readGtfsFile("calendar.txt", emptyList(), ::parseCalendars)
            val calendarDates = readGtfsFile("calendar_dates.txt", emptyList(), ::parseCalendarDates)
            val routesMap = readGtfsFile("routes.txt", emptyMap(), ::parseRoutes)
            val stopsMap = readGtfsFile("stops.txt", emptyMap(), ::parseStops)
            var rawTrips = readGtfsFile("trips.txt", emptyList(), ::parseRawTrips)

            val (activeServiceIds, activePeriod, worksNotes) = resolveActiveServicesAndPeriod(
                calendars = calendars,
                calendarDates = calendarDates,
                targetCal = targetCal
            )

            val tripsMap = buildTripsMap(rawTrips, activeServiceIds)
            rawTrips = emptyList()

            val byCanonical = HashMap<String, MutableList<GtfsTheoreticalDeparture>>()
            val byNormalized = HashMap<String, MutableList<GtfsTheoreticalDeparture>>()
            val tripStopPoints = HashMap<String, MutableList<TripStopPoint>>()

            val stopTimesFile = findFile("stop_times.txt")
            if (stopTimesFile != null && tripsMap.isNotEmpty() && stopsMap.isNotEmpty()) {
                FileInputStream(stopTimesFile).use { fis ->
                    BufferedReader(InputStreamReader(fis, Charsets.UTF_8), 32 * 1024).use { reader ->
                        parseStopTimesStream(
                            reader = reader,
                            tripsMap = tripsMap,
                            stopsMap = stopsMap,
                            routesMap = routesMap,
                            byCanonical = byCanonical,
                            byNormalized = byNormalized,
                            tripStopPoints = tripStopPoints
                        )
                    }
                }
            }

            finalizeSnapshot(
                targetCal = targetCal,
                activePeriod = activePeriod,
                worksNotes = worksNotes,
                activeServiceIds = activeServiceIds,
                tripsMap = tripsMap,
                routesMap = routesMap,
                byCanonical = byCanonical,
                byNormalized = byNormalized,
                tripStopPoints = tripStopPoints
            )
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Erreur indexation GTFS depuis dossier extrait : ${e.message}") }
            null
        }
    }

    internal fun buildSnapshotFromZipBytes(
        bytes: ByteArray,
        targetCal: Calendar = Calendar.getInstance(PARIS_TZ)
    ): Snapshot? {
        return try {
            var calendars: List<GtfsCalendar> = emptyList()
            var calendarDates: List<GtfsCalendarDate> = emptyList()
            var routesMap: Map<String, RouteMeta> = emptyMap()
            var stopsMap: Map<String, StopMeta> = emptyMap()
            var rawTrips: List<RawTrip> = emptyList()

            // Passe 1 : streaming ligne à ligne des fichiers de référence sans charger de gros Strings en RAM
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name.substringAfterLast('/').lowercase(Locale.ROOT)
                    when (name) {
                        "calendar.txt" -> calendars = parseCalendars(zis.bufferedReader(Charsets.UTF_8))
                        "calendar_dates.txt" -> calendarDates = parseCalendarDates(zis.bufferedReader(Charsets.UTF_8))
                        "routes.txt" -> routesMap = parseRoutes(zis.bufferedReader(Charsets.UTF_8))
                        "stops.txt" -> stopsMap = parseStops(zis.bufferedReader(Charsets.UTF_8))
                        "trips.txt" -> rawTrips = parseRawTrips(zis.bufferedReader(Charsets.UTF_8))
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            val (activeServiceIds, activePeriod, worksNotes) = resolveActiveServicesAndPeriod(
                calendars = calendars,
                calendarDates = calendarDates,
                targetCal = targetCal
            )
            calendars = emptyList()
            calendarDates = emptyList()

            val tripsMap = buildTripsMap(rawTrips, activeServiceIds)
            rawTrips = emptyList()

            val byCanonical = HashMap<String, MutableList<GtfsTheoreticalDeparture>>()
            val byNormalized = HashMap<String, MutableList<GtfsTheoreticalDeparture>>()
            val tripStopPoints = HashMap<String, MutableList<TripStopPoint>>()

            // Passe 2 : streaming de stop_times.txt (horaires du jour + séquences complètes d'arrêts par trajet)
            if (tripsMap.isNotEmpty() && stopsMap.isNotEmpty()) {
                ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val name = entry.name.substringAfterLast('/').lowercase(Locale.ROOT)
                        if (name == "stop_times.txt") {
                            val reader = BufferedReader(InputStreamReader(zis, Charsets.UTF_8), 32 * 1024)
                            parseStopTimesStream(
                                reader = reader,
                                tripsMap = tripsMap,
                                stopsMap = stopsMap,
                                routesMap = routesMap,
                                byCanonical = byCanonical,
                                byNormalized = byNormalized,
                                tripStopPoints = tripStopPoints
                            )
                            break
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }

            finalizeSnapshot(
                targetCal = targetCal,
                activePeriod = activePeriod,
                worksNotes = worksNotes,
                activeServiceIds = activeServiceIds,
                tripsMap = tripsMap,
                routesMap = routesMap,
                byCanonical = byCanonical,
                byNormalized = byNormalized,
                tripStopPoints = tripStopPoints
            )
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Erreur indexation GTFS : ${e.message}") }
            null
        }
    }

    private fun parseStopTimesStream(
        reader: BufferedReader,
        tripsMap: Map<String, TripMeta>,
        stopsMap: Map<String, StopMeta>,
        routesMap: Map<String, RouteMeta>,
        byCanonical: HashMap<String, MutableList<GtfsTheoreticalDeparture>>,
        byNormalized: HashMap<String, MutableList<GtfsTheoreticalDeparture>>,
        tripStopPoints: HashMap<String, MutableList<TripStopPoint>>
    ) {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF").lowercase(Locale.ROOT) }
        val tripIdx = headers.indexOf("trip_id")
        val arrIdx = headers.indexOf("arrival_time")
        val depIdx = headers.indexOf("departure_time")
        val stopIdx = headers.indexOf("stop_id")
        val seqIdx = headers.indexOf("stop_sequence")
        if (tripIdx < 0 || stopIdx < 0) return

        val minRequiredSize = maxOf(tripIdx, stopIdx)
        var rowOrder = 0
        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val fastTripId = extractCsvFieldFast(line, tripIdx)
                val trip = if (fastTripId != null) tripsMap[fastTripId] else null
                if (trip != null) {
                    val parts = parseCsvLine(line)
                    if (parts.size > minRequiredSize) {
                        val tripId = parts[tripIdx].trim()
                        val stopId = parts[stopIdx].trim()
                        val stopMeta = stopsMap[stopId]
                        if (stopMeta != null) {
                            val rawArr = if (arrIdx in parts.indices) parts[arrIdx].trim() else ""
                            val rawDepCol = if (depIdx in parts.indices) parts[depIdx].trim() else ""
                            val arrMin = parseTimeToMinutesOfDay(rawArr)
                                ?: parseTimeToMinutesOfDay(rawDepCol)
                                ?: -1
                            val depMin = parseTimeToMinutesOfDay(rawDepCol)
                                ?: parseTimeToMinutesOfDay(rawArr)
                                ?: -1
                            if (trip.collectRouteStops) {
                                val seq = if (seqIdx in parts.indices) {
                                    parts[seqIdx].trim().toIntOrNull() ?: Int.MAX_VALUE
                                } else {
                                    Int.MAX_VALUE
                                }
                                tripStopPoints
                                    .getOrPut(tripId) { ArrayList(20) }
                                    .add(
                                        TripStopPoint(
                                            sequence = seq,
                                            rowOrder = rowOrder++,
                                            displayStopName = stopMeta.displayStopName,
                                            canonicalLower = stopMeta.canonicalLower,
                                            arrMin = arrMin,
                                            depMin = depMin
                                        )
                                    )
                            }
                            if (trip.isActive) {
                                val rawDep = when {
                                    rawDepCol.isNotBlank() -> rawDepCol
                                    rawArr.isNotBlank() -> rawArr
                                    else -> ""
                                }
                                if (rawDep.isNotBlank()) {
                                    val routeMeta = routesMap[trip.routeId]
                                    val dep = GtfsTheoreticalDeparture(
                                        stopId = stopId,
                                        stopName = stopMeta.stopName,
                                        routeId = trip.routeId,
                                        routeShortName = routeMeta?.shortName ?: trip.routeId,
                                        routeLongName = routeMeta?.longName ?: "Ligne ${trip.routeId}",
                                        routeColor = routeMeta?.colorHex ?: "009BD9",
                                        routeTextColor = routeMeta?.textColorHex ?: "FFFFFF",
                                        tripHeadsign = trip.headsign,
                                        departureTime = rawDep
                                    )
                                    byCanonical.getOrPut(stopMeta.canonicalLower) { mutableListOf() }.add(dep)
                                    if (stopMeta.normalizedKey.isNotBlank() &&
                                        stopMeta.normalizedKey != stopMeta.canonicalLower
                                    ) {
                                        byNormalized.getOrPut(stopMeta.normalizedKey) { mutableListOf() }.add(dep)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            line = reader.readLine()
        }
    }

    private fun finalizeSnapshot(
        targetCal: Calendar,
        activePeriod: IdelisPeriod,
        worksNotes: List<String>,
        activeServiceIds: Set<String>,
        tripsMap: Map<String, TripMeta>,
        routesMap: Map<String, RouteMeta>,
        byCanonical: HashMap<String, MutableList<GtfsTheoreticalDeparture>>,
        byNormalized: HashMap<String, MutableList<GtfsTheoreticalDeparture>>,
        tripStopPoints: HashMap<String, MutableList<TripStopPoint>>
    ): Snapshot {
        val routeDirectionsByLine = buildRouteDirectionsByLine(
            tripsMap = tripsMap,
            routesMap = routesMap,
            tripStopPoints = tripStopPoints
        )
        tripStopPoints.clear()

        val routeColorsByLine = HashMap<String, Pair<String, String>>()
        for ((routeId, meta) in routesMap) {
            val colorPair = meta.colorHex to meta.textColorHex
            val aliases = buildLineCodeAliases(meta.shortName) +
                buildLineCodeAliases(routeId) +
                if (meta.longName.contains("ovaligne", ignoreCase = true)) {
                    buildLineCodeAliases(OVALIGNE_LINE_CODE)
                } else {
                    emptyList()
                }
            for (alias in aliases) {
                if (alias.isNotBlank()) {
                    routeColorsByLine.putIfAbsent(alias, colorPair)
                }
            }
        }

        val todayStr = currentDateString(targetCal)
        runCatching {
            Log.d(
                TAG,
                "Index GTFS prêt pour $todayStr (${activePeriod.label}) : " +
                    "${activeServiceIds.size} services actifs, ${tripsMap.size} trajets, " +
                    "${byCanonical.size} arrêts indexés, ${routeDirectionsByLine.size} lignes ordonnées"
            )
        }

        return Snapshot(
            dateStr = todayStr,
            activePeriod = activePeriod,
            worksNotes = worksNotes,
            departuresByCanonicalStop = byCanonical,
            departuresByNormalizedStop = byNormalized,
            activeServiceIds = activeServiceIds,
            routeDirectionsByLine = routeDirectionsByLine,
            routeColorsByLine = routeColorsByLine
        )
    }

    private data class TripPatternSchedule(
        val tripId: String,
        val isActive: Boolean,
        val stops: List<String>,
        val signature: String,
        val arrivalMinutes: IntArray,
        val departureMinutes: IntArray
    )

    private fun buildRouteDirectionsByLine(
        tripsMap: Map<String, TripMeta>,
        routesMap: Map<String, RouteMeta>,
        tripStopPoints: Map<String, List<TripStopPoint>>
    ): Map<String, List<RouteDirectionStops>> {
        if (tripStopPoints.isEmpty()) return emptyMap()

        // Regrouper par (code ligne normalisé, direction/headsign)
        val grouped = HashMap<String, MutableMap<String, MutableList<TripPatternSchedule>>>()
        val displayHeadsigns = HashMap<String, String>()
        val rawRouteIdsByLine = HashMap<String, MutableSet<String>>()

        for ((tripId, points) in tripStopPoints) {
            if (points.isEmpty()) continue
            val trip = tripsMap[tripId] ?: continue
            val sorted = points.sortedWith(compareBy<TripStopPoint>({ it.sequence }, { it.rowOrder }))

            val orderedClean = ArrayList<String>(sorted.size)
            val orderedCanons = ArrayList<String>(sorted.size)
            val orderedArrMins = ArrayList<Int>(sorted.size)
            val orderedDepMins = ArrayList<Int>(sorted.size)
            var prevCanon: String? = null
            for (pt in sorted) {
                val canon = pt.canonicalLower
                if (canon != prevCanon) {
                    orderedClean.add(pt.displayStopName)
                    orderedCanons.add(canon)
                    orderedArrMins.add(pt.arrMin)
                    orderedDepMins.add(pt.depMin)
                    prevCanon = canon
                } else if (orderedClean.isNotEmpty()) {
                    val lastIdx = orderedClean.lastIndex
                    if (orderedArrMins[lastIdx] < 0 && pt.arrMin >= 0) {
                        orderedArrMins[lastIdx] = pt.arrMin
                    }
                    if (pt.depMin >= 0) {
                        orderedDepMins[lastIdx] = pt.depMin
                    }
                }
            }
            if (orderedClean.isEmpty()) continue
            interpolateMissingStopTimes(orderedArrMins, orderedDepMins)

            val routeMeta = routesMap[trip.routeId]
            val rawShort = routeMeta?.shortName ?: trip.routeId
            val aliases = buildLineCodeAliases(rawShort)
            val lineKey = aliases.firstOrNull {
                !it.startsWith("LIGNE") && !it.startsWith("CHRONOBUS") && !it.startsWith("TEMPORIS")
            } ?: aliases.firstOrNull() ?: continue
            rawRouteIdsByLine.getOrPut(lineKey) { HashSet() }.add(trip.routeId)
            if (routeMeta?.longName?.contains("ovaligne", ignoreCase = true) == true) {
                rawRouteIdsByLine.getOrPut(lineKey) { HashSet() }.add(OVALIGNE_LINE_CODE)
            }

            val rawHead = trip.headsign.trim()
            val headsign = rawHead.ifBlank { orderedClean.last() }
            // Inclure direction_id si le headsign était vide dans trips.txt pour ne jamais fusionner Aller et Retour
            val dirSuffix = if (rawHead.isBlank()) "|dir:${trip.directionId}" else ""
            val dirNormKey = "${lineKey}|${headsign.lowercase(Locale.ROOT)}$dirSuffix"
            displayHeadsigns.putIfAbsent(dirNormKey, headsign)

            val signature = orderedCanons.joinToString("|")
            val dirMap = grouped.getOrPut(lineKey) { LinkedHashMap() }
            dirMap.getOrPut(dirNormKey) { mutableListOf() }.add(
                TripPatternSchedule(
                    tripId = tripId,
                    isActive = trip.isActive,
                    stops = orderedClean,
                    signature = signature,
                    arrivalMinutes = orderedArrMins.toIntArray(),
                    departureMinutes = orderedDepMins.toIntArray()
                )
            )
        }

        val result = HashMap<String, List<RouteDirectionStops>>()
        for ((lineKey, dirMap) in grouped) {
            val dirList = dirMap.entries.mapNotNull { (dirNormKey, tripSchedules) ->
                val headsign = displayHeadsigns[dirNormKey] ?: return@mapNotNull null
                val uniquePatterns = LinkedHashMap<String, List<String>>()
                for (ts in tripSchedules) {
                    val existing = uniquePatterns[ts.signature]
                    if (existing == null || ts.stops.size > existing.size) {
                        uniquePatterns[ts.signature] = ts.stops
                    }
                }
                val sortedEntries = uniquePatterns.entries
                    .sortedByDescending { it.value.size }
                    .take(64)
                val patternIndexBySig = HashMap<String, Int>(sortedEntries.size)
                val sortedPatterns = ArrayList<List<String>>(sortedEntries.size)
                sortedEntries.forEachIndexed { idx, entry ->
                    patternIndexBySig[entry.key] = idx
                    sortedPatterns.add(entry.value)
                }

                val scheduledTrips = tripSchedules.mapNotNull { ts ->
                    val pIdx = patternIndexBySig[ts.signature] ?: return@mapNotNull null
                    ScheduledTripTimes(
                        tripId = ts.tripId,
                        patternIndex = pIdx,
                        isActive = ts.isActive,
                        arrivalMinutes = ts.arrivalMinutes,
                        departureMinutes = ts.departureMinutes
                    )
                }.sortedBy { trip ->
                    trip.departureMinutes.firstOrNull { it >= 0 }
                        ?: trip.arrivalMinutes.firstOrNull { it >= 0 }
                        ?: Int.MAX_VALUE
                }

                RouteDirectionStops(
                    headsign = headsign,
                    stopPatterns = sortedPatterns,
                    scheduledTrips = scheduledTrips
                )
            }
            if (dirList.isNotEmpty()) {
                for (alias in buildLineCodeAliases(lineKey)) {
                    result.putIfAbsent(alias, dirList)
                }
                rawRouteIdsByLine[lineKey]?.forEach { routeId ->
                    for (alias in buildLineCodeAliases(routeId)) {
                        result.putIfAbsent(alias, dirList)
                    }
                }
            }
        }
        return result
    }

    private fun interpolateMissingStopTimes(
        arrMins: MutableList<Int>,
        depMins: MutableList<Int>
    ) {
        val count = arrMins.size
        if (count <= 1) return

        val timedIndices = ArrayList<Int>(count)
        for (i in 0 until count) {
            if (arrMins[i] >= 0 || depMins[i] >= 0) {
                timedIndices.add(i)
            }
        }
        if (timedIndices.isEmpty()) return

        val firstIdx = timedIndices.first()
        val firstTime = arrMins[firstIdx].takeIf { it >= 0 } ?: depMins[firstIdx]
        for (i in 0 until firstIdx) {
            if (arrMins[i] < 0) arrMins[i] = firstTime
            if (depMins[i] < 0) depMins[i] = firstTime
        }

        for (k in 0 until timedIndices.lastIndex) {
            val a = timedIndices[k]
            val b = timedIndices[k + 1]
            if (b - a <= 1) continue

            val tStart = depMins[a].takeIf { it >= 0 } ?: arrMins[a]
            var tEnd = arrMins[b].takeIf { it >= 0 } ?: depMins[b]
            if (tEnd < tStart && (tStart - tEnd) > 720) {
                tEnd += 1440
            }
            val span = (b - a).toDouble()
            for (j in (a + 1) until b) {
                val ratio = (j - a).toDouble() / span
                val interpolated = tStart + kotlin.math.round((tEnd - tStart) * ratio).toInt()
                if (arrMins[j] < 0) arrMins[j] = interpolated
                if (depMins[j] < 0) depMins[j] = interpolated
            }
        }

        val lastIdx = timedIndices.last()
        val lastTime = depMins[lastIdx].takeIf { it >= 0 } ?: arrMins[lastIdx]
        for (i in (lastIdx + 1) until count) {
            if (arrMins[i] < 0) arrMins[i] = lastTime
            if (depMins[i] < 0) depMins[i] = lastTime
        }
    }

    internal data class ResolvedCalendar(
        val activeServiceIds: Set<String>,
        val period: IdelisPeriod,
        val worksNotes: List<String>
    )

    internal fun resolveActiveServicesAndPeriod(
        calendars: List<GtfsCalendar>,
        calendarDates: List<GtfsCalendarDate>,
        targetCal: Calendar = Calendar.getInstance(PARIS_TZ)
    ): ResolvedCalendar {
        val todayStr = currentDateString(targetCal)
        val dayOfWeek = targetCal.get(Calendar.DAY_OF_WEEK)
        val worksNotes = mutableListOf<String>()

        fun runsOnDay(c: GtfsCalendar, dow: Int): Boolean = when (dow) {
            Calendar.MONDAY -> c.monday == 1
            Calendar.TUESDAY -> c.tuesday == 1
            Calendar.WEDNESDAY -> c.wednesday == 1
            Calendar.THURSDAY -> c.thursday == 1
            Calendar.FRIDAY -> c.friday == 1
            Calendar.SATURDAY -> c.saturday == 1
            Calendar.SUNDAY -> c.sunday == 1
            else -> false
        }

        val activeServices = mutableSetOf<String>()
        for (cal in calendars) {
            if (runsOnDay(cal, dayOfWeek) && todayStr >= cal.startDate && todayStr <= cal.endDate) {
                activeServices.add(cal.serviceId)
            }
        }

        var hasWeekdayRemovalToday = false
        for (exc in calendarDates) {
            if (exc.date == todayStr) {
                when (exc.exceptionType) {
                    1 -> activeServices.add(exc.serviceId)
                    2 -> {
                        activeServices.remove(exc.serviceId)
                        hasWeekdayRemovalToday = true
                        worksNotes.add("Service adapté / exception pour ${exc.serviceId}")
                    }
                }
            }
        }

        // Fallback si l'archive GTFS provient d'une capture antérieure (ex: Wayback Machine dont endDate < todayStr)
        if (activeServices.isEmpty() && calendars.isNotEmpty()) {
            val matchingDayCals = calendars.filter { runsOnDay(it, dayOfWeek) }
            val latestEnd = matchingDayCals.maxOfOrNull { it.endDate }
            val latestMatches = if (latestEnd != null) {
                matchingDayCals.filter { it.endDate == latestEnd }
            } else {
                matchingDayCals
            }
            val nonPvs = latestMatches.filterNot { it.serviceId.contains("PVS", ignoreCase = true) }
            val chosen = if (nonPvs.isNotEmpty()) nonPvs else latestMatches
            chosen.forEach { activeServices.add(it.serviceId) }
        }

        // Fallback supplémentaire si le GTFS utilise uniquement calendar_dates.txt sans calendar.txt
        if (activeServices.isEmpty() && calendarDates.isNotEmpty()) {
            val parseDateFmt = SimpleDateFormat("yyyyMMdd", Locale.FRANCE).apply { timeZone = PARIS_TZ }
            val probeCal = Calendar.getInstance(PARIS_TZ)
            val addedByDate = calendarDates.filter { it.exceptionType == 1 }.groupBy { it.date }
            val bestDate = addedByDate.keys.sortedDescending().firstOrNull { dateStr ->
                try {
                    val d = parseDateFmt.parse(dateStr) ?: return@firstOrNull false
                    probeCal.time = d
                    probeCal.get(Calendar.DAY_OF_WEEK) == dayOfWeek
                } catch (_: Exception) {
                    false
                }
            }
            if (bestDate != null) {
                addedByDate[bestDate].orEmpty().forEach { activeServices.add(it.serviceId) }
            }
        }

        val isHoliday = isFrenchPublicHoliday(targetCal)
        val hasDimOrFerie = activeServices.any {
            it.contains("DIM", ignoreCase = true) ||
                it.contains("FERIE", ignoreCase = true) ||
                it.contains("VERTE", ignoreCase = true)
        }
        val hasScolaire = activeServices.any {
            it.contains("SCO", ignoreCase = true) || it.contains("ORANGE", ignoreCase = true)
        }
        val hasNonScolaire = activeServices.any {
            it.contains("PVS", ignoreCase = true) ||
                it.contains("VAC", ignoreCase = true) ||
                it.contains("BLEU", ignoreCase = true) ||
                it.contains("ETE", ignoreCase = true) ||
                it.contains("NON_SCO", ignoreCase = true)
        }
        val hasBlanche = activeServices.any {
            it.contains("BLANCHE", ignoreCase = true)
        }

        val period = when {
            isHoliday -> IdelisPeriod.VERTE
            dayOfWeek == Calendar.SUNDAY -> IdelisPeriod.VERTE
            dayOfWeek == Calendar.SATURDAY -> IdelisPeriod.GRISE
            hasDimOrFerie && !hasScolaire && !hasNonScolaire && activeServices.none {
                it.contains("SEM", ignoreCase = true)
            } -> IdelisPeriod.VERTE
            hasWeekdayRemovalToday && activeServices.isEmpty() -> IdelisPeriod.VERTE
            hasBlanche && !hasScolaire && !hasNonScolaire -> IdelisPeriod.BLANCHE
            hasNonScolaire && !hasScolaire -> IdelisPeriod.BLEUE
            else -> IdelisPeriod.ORANGE
        }

        return ResolvedCalendar(
            activeServiceIds = activeServices,
            period = period,
            worksNotes = worksNotes.distinct()
        )
    }

    private fun parseCalendars(reader: java.io.BufferedReader): List<GtfsCalendar> {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return emptyList()
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF") }
        val serviceIdIdx = headers.indexOf("service_id")
        val monIdx = headers.indexOf("monday")
        val tueIdx = headers.indexOf("tuesday")
        val wedIdx = headers.indexOf("wednesday")
        val thuIdx = headers.indexOf("thursday")
        val friIdx = headers.indexOf("friday")
        val satIdx = headers.indexOf("saturday")
        val sunIdx = headers.indexOf("sunday")
        val startIdx = headers.indexOf("start_date")
        val endIdx = headers.indexOf("end_date")
        if (serviceIdIdx < 0) return emptyList()

        val out = mutableListOf<GtfsCalendar>()
        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val parts = parseCsvLine(line)
                if (parts.size > serviceIdIdx) {
                    val serviceId = parts[serviceIdIdx].trim()
                    if (serviceId.isNotBlank()) {
                        out.add(
                            GtfsCalendar(
                                serviceId = serviceId,
                                monday = parts.getOrNull(monIdx)?.toIntOrNull() ?: 0,
                                tuesday = parts.getOrNull(tueIdx)?.toIntOrNull() ?: 0,
                                wednesday = parts.getOrNull(wedIdx)?.toIntOrNull() ?: 0,
                                thursday = parts.getOrNull(thuIdx)?.toIntOrNull() ?: 0,
                                friday = parts.getOrNull(friIdx)?.toIntOrNull() ?: 0,
                                saturday = parts.getOrNull(satIdx)?.toIntOrNull() ?: 0,
                                sunday = parts.getOrNull(sunIdx)?.toIntOrNull() ?: 0,
                                startDate = parts.getOrNull(startIdx)?.trim().orEmpty(),
                                endDate = parts.getOrNull(endIdx)?.trim().orEmpty()
                            )
                        )
                    }
                }
            }
            line = reader.readLine()
        }
        return out
    }

    private fun parseCalendarDates(reader: java.io.BufferedReader): List<GtfsCalendarDate> {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return emptyList()
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF") }
        val serviceIdIdx = headers.indexOf("service_id")
        val dateIdx = headers.indexOf("date")
        val excIdx = headers.indexOf("exception_type")
        if (serviceIdIdx < 0 || dateIdx < 0) return emptyList()

        val out = mutableListOf<GtfsCalendarDate>()
        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val parts = parseCsvLine(line)
                if (parts.size > maxOf(serviceIdIdx, dateIdx)) {
                    val serviceId = parts[serviceIdIdx].trim()
                    val date = parts[dateIdx].trim()
                    val exc = parts.getOrNull(excIdx)?.trim()?.toIntOrNull() ?: 1
                    if (serviceId.isNotBlank() && date.isNotBlank()) {
                        out.add(GtfsCalendarDate(serviceId = serviceId, date = date, exceptionType = exc))
                    }
                }
            }
            line = reader.readLine()
        }
        return out
    }

    private fun parseRoutes(reader: java.io.BufferedReader): Map<String, RouteMeta> {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return emptyMap()
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF") }
        val idIdx = headers.indexOf("route_id")
        val shortIdx = headers.indexOf("route_short_name")
        val longIdx = headers.indexOf("route_long_name")
        val colorIdx = headers.indexOf("route_color")
        val textIdx = headers.indexOf("route_text_color")
        if (idIdx < 0) return emptyMap()

        val map = HashMap<String, RouteMeta>()
        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val parts = parseCsvLine(line)
                val id = parts.getOrNull(idIdx)?.trim().orEmpty()
                if (id.isNotBlank()) {
                    val shortName = parts.getOrNull(shortIdx)?.trim()?.takeIf { it.isNotBlank() } ?: id
                    val longName = parts.getOrNull(longIdx)?.trim()?.takeIf { it.isNotBlank() } ?: "Ligne $shortName"
                    val color = parts.getOrNull(colorIdx)?.trim()?.removePrefix("#")?.takeIf { it.isNotBlank() } ?: "009BD9"
                    val text = parts.getOrNull(textIdx)?.trim()?.removePrefix("#")?.takeIf { it.isNotBlank() } ?: "FFFFFF"
                    map[id] = RouteMeta(shortName, longName, color, text)
                }
            }
            line = reader.readLine()
        }
        return map
    }

    private fun parseStops(reader: java.io.BufferedReader): Map<String, StopMeta> {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return emptyMap()
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF").lowercase(Locale.ROOT) }
        val idIdx = headers.indexOf("stop_id")
        val nameIdx = headers.indexOf("stop_name")
        if (idIdx < 0 || nameIdx < 0) return emptyMap()

        val map = HashMap<String, StopMeta>()
        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val parts = parseCsvLine(line)
                val id = parts.getOrNull(idIdx)?.trim().orEmpty()
                val name = parts.getOrNull(nameIdx)?.trim().orEmpty()
                if (id.isNotBlank() && name.isNotBlank()) {
                    val displayName = cleanStopNameForRouteDisplay(name)
                    val canonical = IdelisRepository.getCanonicalStopName(displayName).lowercase(Locale.ROOT)
                    val normalized = normalizeStopKey(name)
                    map[id] = StopMeta(name, displayName, canonical, normalized)
                }
            }
            line = reader.readLine()
        }
        return map
    }

    private fun parseRawTrips(reader: java.io.BufferedReader): List<RawTrip> {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return emptyList()
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF").lowercase(Locale.ROOT) }
        val tripIdIdx = headers.indexOf("trip_id")
        val routeIdIdx = headers.indexOf("route_id")
        val serviceIdIdx = headers.indexOf("service_id")
        val headsignIdx = headers.indexOf("trip_headsign")
        val directionIdIdx = headers.indexOf("direction_id")
        if (tripIdIdx < 0 || routeIdIdx < 0) return emptyList()

        val rawTrips = ArrayList<RawTrip>(1024)
        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val parts = parseCsvLine(line)
                val tripId = parts.getOrNull(tripIdIdx)?.trim().orEmpty()
                val routeId = parts.getOrNull(routeIdIdx)?.trim().orEmpty()
                if (tripId.isNotBlank() && routeId.isNotBlank()) {
                    val serviceId = parts.getOrNull(serviceIdIdx)?.trim().orEmpty()
                    val headsign = parts.getOrNull(headsignIdx)?.trim().orEmpty()
                    val directionId = parts.getOrNull(directionIdIdx)?.trim().orEmpty()
                    rawTrips.add(RawTrip(tripId, routeId, serviceId, headsign, directionId))
                }
            }
            line = reader.readLine()
        }
        return rawTrips
    }

    private fun buildTripsMap(
        rawTrips: List<RawTrip>,
        activeServiceIds: Set<String>
    ): Map<String, TripMeta> {
        if (rawTrips.isEmpty()) return emptyMap()
        val filterByService = activeServiceIds.isNotEmpty()
        val activeRouteHeadsigns = HashSet<String>()
        val activeFlags = BooleanArray(rawTrips.size)

        for ((idx, rt) in rawTrips.withIndex()) {
            val isActive = !filterByService || rt.serviceId in activeServiceIds
            activeFlags[idx] = isActive
            if (isActive) {
                activeRouteHeadsigns.add("${rt.routeId}|${rt.directionId}|${rt.headsign.lowercase(Locale.ROOT)}")
            }
        }

        val map = HashMap<String, TripMeta>(rawTrips.size)
        val inactiveIndicesByKey = HashMap<String, MutableList<Int>>()
        for ((idx, rt) in rawTrips.withIndex()) {
            if (activeFlags[idx]) {
                map[rt.tripId] = TripMeta(
                    routeId = rt.routeId,
                    serviceId = rt.serviceId,
                    headsign = rt.headsign,
                    directionId = rt.directionId,
                    isActive = true,
                    collectRouteStops = true
                )
            } else {
                val routeHeadKey = "${rt.routeId}|${rt.directionId}|${rt.headsign.lowercase(Locale.ROOT)}"
                if (routeHeadKey !in activeRouteHeadsigns) {
                    inactiveIndicesByKey.getOrPut(routeHeadKey) { mutableListOf() }.add(idx)
                }
            }
        }

        // Échantillonner jusqu'à 48 trajets répartis sur toute la journée par couple ligne/sens sans service actif
        // pour limiter la mémoire tout en couvrant matin, après-midi et soirée.
        val maxInactiveSamplesPerKey = 48
        for ((_, indices) in inactiveIndicesByKey) {
            if (indices.size <= maxInactiveSamplesPerKey) {
                for (idx in indices) {
                    val rt = rawTrips[idx]
                    map[rt.tripId] = TripMeta(
                        routeId = rt.routeId,
                        serviceId = rt.serviceId,
                        headsign = rt.headsign,
                        directionId = rt.directionId,
                        isActive = false,
                        collectRouteStops = true
                    )
                }
            } else {
                val step = indices.size.toDouble() / maxInactiveSamplesPerKey
                var cursor = 0.0
                var picked = 0
                while (picked < maxInactiveSamplesPerKey && cursor < indices.size) {
                    val rt = rawTrips[indices[cursor.toInt().coerceAtMost(indices.lastIndex)]]
                    map[rt.tripId] = TripMeta(
                        routeId = rt.routeId,
                        serviceId = rt.serviceId,
                        headsign = rt.headsign,
                        directionId = rt.directionId,
                        isActive = false,
                        collectRouteStops = true
                    )
                    cursor += step
                    picked++
                }
            }
        }
        return map
    }

    private fun parseCsvLine(line: String): List<String> {
        if (!line.contains('"')) {
            return line.split(',')
        }
        val result = mutableListOf<String>()
        var inQuotes = false
        val current = StringBuilder()
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    result.add(current.toString().trim())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
        }
        result.add(current.toString().trim())
        return result
    }

    private fun extractCsvFieldFast(line: String, targetIdx: Int): String? {
        if (targetIdx < 0) return null
        if (line.indexOf('"') >= 0) {
            return parseCsvLine(line).getOrNull(targetIdx)?.trim()
        }
        var col = 0
        var start = 0
        while (col < targetIdx) {
            val comma = line.indexOf(',', start)
            if (comma < 0) return null
            start = comma + 1
            col++
        }
        val end = line.indexOf(',', start)
        return if (end < 0) line.substring(start).trim() else line.substring(start, end).trim()
    }

    private const val SNAPSHOT_BINARY_MAGIC = 0x47544653 // "GTFS"
    private const val SNAPSHOT_BINARY_VERSION = 1

    private fun DataOutputStream.writeLenString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readLenString(): String {
        val len = readInt()
        if (len < 0 || len > 16 * 1024 * 1024) {
            throw IllegalStateException("Invalid string length: $len")
        }
        if (len == 0) return ""
        val bytes = ByteArray(len)
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    fun writeSnapshotBinary(snapshot: Snapshot, output: OutputStream) {
        val stringList = ArrayList<String>(4096)
        val stringIds = HashMap<String, Int>(4096)
        fun intern(s: String): Int {
            val existing = stringIds[s]
            if (existing != null) return existing
            val id = stringList.size
            stringList.add(s)
            stringIds[s] = id
            return id
        }

        val depList = ArrayList<GtfsTheoreticalDeparture>(4096)
        val depIds = IdentityHashMap<GtfsTheoreticalDeparture, Int>(4096)
        fun internDep(dep: GtfsTheoreticalDeparture): Int {
            val existing = depIds[dep]
            if (existing != null) return existing
            val id = depList.size
            depList.add(dep)
            depIds[dep] = id
            return id
        }

        val canonicalEntries = snapshot.departuresByCanonicalStop.entries.map { (k, list) ->
            intern(k) to IntArray(list.size) { idx -> internDep(list[idx]) }
        }
        val normalizedEntries = snapshot.departuresByNormalizedStop.entries.map { (k, list) ->
            intern(k) to IntArray(list.size) { idx -> internDep(list[idx]) }
        }

        val uniqueDirLists = ArrayList<List<RouteDirectionStops>>(64)
        val dirListIds = IdentityHashMap<List<RouteDirectionStops>, Int>(64)
        fun internDirList(list: List<RouteDirectionStops>): Int {
            val existing = dirListIds[list]
            if (existing != null) return existing
            val id = uniqueDirLists.size
            uniqueDirLists.add(list)
            dirListIds[list] = id
            return id
        }

        val routeDirEntries = snapshot.routeDirectionsByLine.entries.map { (k, list) ->
            intern(k) to internDirList(list)
        }

        // Intern all strings in departures & route directions before writing string table
        val depStringIndices = Array(depList.size) { idx ->
            val d = depList[idx]
            intArrayOf(
                intern(d.stopId),
                intern(d.stopName),
                intern(d.routeId),
                intern(d.routeShortName),
                intern(d.routeLongName),
                intern(d.routeColor),
                intern(d.routeTextColor),
                intern(d.tripHeadsign),
                intern(d.departureTime)
            )
        }

        val payloadOut = ByteArrayOutputStream(64 * 1024)
        DataOutputStream(payloadOut).use { p ->
            // 1. Departures table
            p.writeInt(depStringIndices.size)
            for (fields in depStringIndices) {
                for (f in fields) {
                    p.writeInt(f)
                }
            }

            // 2. Canonical stop departures
            p.writeInt(canonicalEntries.size)
            for ((keyIdx, arr) in canonicalEntries) {
                p.writeInt(keyIdx)
                p.writeInt(arr.size)
                for (depIdx in arr) p.writeInt(depIdx)
            }

            // 3. Normalized stop departures
            p.writeInt(normalizedEntries.size)
            for ((keyIdx, arr) in normalizedEntries) {
                p.writeInt(keyIdx)
                p.writeInt(arr.size)
                for (depIdx in arr) p.writeInt(depIdx)
            }

            // 4. Route directions
            p.writeInt(uniqueDirLists.size)
            for (dirList in uniqueDirLists) {
                p.writeInt(dirList.size)
                for (dir in dirList) {
                    p.writeInt(intern(dir.headsign))
                    p.writeInt(dir.stopPatterns.size)
                    for (pattern in dir.stopPatterns) {
                        p.writeInt(pattern.size)
                        for (stopName in pattern) {
                            p.writeInt(intern(stopName))
                        }
                    }
                    p.writeInt(dir.scheduledTrips.size)
                    for (trip in dir.scheduledTrips) {
                        p.writeInt(intern(trip.tripId))
                        p.writeInt(trip.patternIndex)
                        p.writeBoolean(trip.isActive)
                        p.writeInt(trip.arrivalMinutes.size)
                        for (m in trip.arrivalMinutes) p.writeInt(m)
                        p.writeInt(trip.departureMinutes.size)
                        for (m in trip.departureMinutes) p.writeInt(m)
                    }
                }
            }

            // 5. Line key -> dirList index map
            p.writeInt(routeDirEntries.size)
            for ((keyIdx, dirListIdx) in routeDirEntries) {
                p.writeInt(keyIdx)
                p.writeInt(dirListIdx)
            }
        }

        val dos = DataOutputStream(BufferedOutputStream(output, 64 * 1024))
        dos.writeInt(SNAPSHOT_BINARY_MAGIC)
        dos.writeInt(SNAPSHOT_BINARY_VERSION)
        dos.writeLenString(snapshot.dateStr)
        dos.writeLenString(snapshot.activePeriod.name)

        dos.writeInt(snapshot.worksNotes.size)
        for (note in snapshot.worksNotes) {
            dos.writeLenString(note)
        }

        dos.writeInt(snapshot.activeServiceIds.size)
        for (svc in snapshot.activeServiceIds) {
            dos.writeLenString(svc)
        }

        dos.writeInt(snapshot.routeColorsByLine.size)
        for ((k, pair) in snapshot.routeColorsByLine) {
            dos.writeLenString(k)
            dos.writeLenString(pair.first)
            dos.writeLenString(pair.second)
        }

        dos.writeInt(stringList.size)
        for (s in stringList) {
            dos.writeLenString(s)
        }

        dos.write(payloadOut.toByteArray())
        dos.flush()
    }

    fun readSnapshotBinary(
        input: InputStream,
        expectedDateStr: String? = null
    ): Snapshot? {
        return try {
            val dis = DataInputStream(BufferedInputStream(input, 64 * 1024))
            val magic = dis.readInt()
            if (magic != SNAPSHOT_BINARY_MAGIC) return null
            val version = dis.readInt()
            if (version != SNAPSHOT_BINARY_VERSION) return null

            val dateStr = dis.readLenString()
            if (expectedDateStr != null && dateStr != expectedDateStr) {
                return null
            }

            val periodName = dis.readLenString()
            val activePeriod = IdelisPeriod.entries.firstOrNull { it.name == periodName }
                ?: detectDefaultPeriod()

            val worksCount = dis.readInt()
            val worksNotes = ArrayList<String>(worksCount.coerceAtLeast(0))
            for (i in 0 until worksCount) {
                worksNotes.add(dis.readLenString())
            }

            val activeSvcCount = dis.readInt()
            val activeServiceIds = HashSet<String>(activeSvcCount.coerceAtLeast(0) * 2 + 1)
            for (i in 0 until activeSvcCount) {
                activeServiceIds.add(dis.readLenString())
            }

            val colorsCount = dis.readInt()
            val routeColorsByLine = HashMap<String, Pair<String, String>>(colorsCount.coerceAtLeast(0) * 2 + 1)
            for (i in 0 until colorsCount) {
                val k = dis.readLenString()
                val c1 = dis.readLenString()
                val c2 = dis.readLenString()
                routeColorsByLine[k] = c1 to c2
            }

            val poolSize = dis.readInt()
            val pool = Array(poolSize) { dis.readLenString() }

            val depCount = dis.readInt()
            val deps = Array(depCount) {
                GtfsTheoreticalDeparture(
                    stopId = pool[dis.readInt()],
                    stopName = pool[dis.readInt()],
                    routeId = pool[dis.readInt()],
                    routeShortName = pool[dis.readInt()],
                    routeLongName = pool[dis.readInt()],
                    routeColor = pool[dis.readInt()],
                    routeTextColor = pool[dis.readInt()],
                    tripHeadsign = pool[dis.readInt()],
                    departureTime = pool[dis.readInt()]
                )
            }

            val canonicalCount = dis.readInt()
            val byCanonical = HashMap<String, List<GtfsTheoreticalDeparture>>(canonicalCount * 2 + 1)
            for (i in 0 until canonicalCount) {
                val key = pool[dis.readInt()]
                val listSize = dis.readInt()
                val list = ArrayList<GtfsTheoreticalDeparture>(listSize)
                for (j in 0 until listSize) {
                    list.add(deps[dis.readInt()])
                }
                byCanonical[key] = list
            }

            val normalizedCount = dis.readInt()
            val byNormalized = HashMap<String, List<GtfsTheoreticalDeparture>>(normalizedCount * 2 + 1)
            for (i in 0 until normalizedCount) {
                val key = pool[dis.readInt()]
                val listSize = dis.readInt()
                val list = ArrayList<GtfsTheoreticalDeparture>(listSize)
                for (j in 0 until listSize) {
                    list.add(deps[dis.readInt()])
                }
                byNormalized[key] = list
            }

            val dirListsCount = dis.readInt()
            val uniqueDirLists = ArrayList<List<RouteDirectionStops>>(dirListsCount)
            for (i in 0 until dirListsCount) {
                val dirsInLine = dis.readInt()
                val dirList = ArrayList<RouteDirectionStops>(dirsInLine)
                for (d in 0 until dirsInLine) {
                    val headsign = pool[dis.readInt()]
                    val patternsCount = dis.readInt()
                    val patterns = ArrayList<List<String>>(patternsCount)
                    for (p in 0 until patternsCount) {
                        val patLen = dis.readInt()
                        val pat = ArrayList<String>(patLen)
                        for (s in 0 until patLen) {
                            pat.add(pool[dis.readInt()])
                        }
                        patterns.add(pat)
                    }
                    val tripsCount = dis.readInt()
                    val trips = ArrayList<ScheduledTripTimes>(tripsCount)
                    for (t in 0 until tripsCount) {
                        val tripId = pool[dis.readInt()]
                        val patternIndex = dis.readInt()
                        val isActive = dis.readBoolean()
                        val arrLen = dis.readInt()
                        val arrMins = IntArray(arrLen) { dis.readInt() }
                        val depLen = dis.readInt()
                        val depMins = IntArray(depLen) { dis.readInt() }
                        trips.add(
                            ScheduledTripTimes(
                                tripId = tripId,
                                patternIndex = patternIndex,
                                isActive = isActive,
                                arrivalMinutes = arrMins,
                                departureMinutes = depMins
                            )
                        )
                    }
                    dirList.add(
                        RouteDirectionStops(
                            headsign = headsign,
                            stopPatterns = patterns,
                            scheduledTrips = trips
                        )
                    )
                }
                uniqueDirLists.add(dirList)
            }

            val routeDirMapSize = dis.readInt()
            val routeDirectionsByLine = HashMap<String, List<RouteDirectionStops>>(routeDirMapSize * 2 + 1)
            for (i in 0 until routeDirMapSize) {
                val key = pool[dis.readInt()]
                val listIdx = dis.readInt()
                routeDirectionsByLine[key] = uniqueDirLists[listIdx]
            }

            Snapshot(
                dateStr = dateStr,
                activePeriod = activePeriod,
                worksNotes = worksNotes,
                departuresByCanonicalStop = byCanonical,
                departuresByNormalizedStop = byNormalized,
                activeServiceIds = activeServiceIds,
                routeDirectionsByLine = routeDirectionsByLine,
                routeColorsByLine = routeColorsByLine
            )
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Erreur lecture snapshot GTFS binaire : ${e.message}") }
            null
        }
    }
}
