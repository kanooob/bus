package com.example.data.remote

import android.util.Log
import androidx.room.withTransaction
import com.example.BuildConfig
import com.example.data.local.IdelisDatabase
import com.example.data.model.GtfsRoute
import com.example.data.model.GtfsStop
import com.example.data.model.GtfsStopTime
import com.example.data.model.GtfsSyncReport
import com.example.data.model.GtfsTrip
import com.example.data.model.IdelisPeriod
import com.example.data.remote.NetworkErrorHelper.rethrowIfCancellation
import com.example.data.repository.IdelisRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Service dédié au téléchargement et à l'analyse complète du fichier ZIP GTFS d'Idelis
 * via l'export JSON OpenDataSoft
 * (https://data.idelis.fr/api/explore/v2.1/catalog/datasets/fichier-des-donnees-theoriques-du-reseau-idelis-au-format-gtfs/exports/json/?lang=fr&timezone=Europe%2FParis)
 * et des autres jeux de données complémentaires OpenDataSoft (liste des PR, vélos, véhicules, grilles).
 *
 * Extrait et parse en mémoire/streaming :
 * - stops.txt -> Arrêts géolocalisés avec regroupement canonique des quais
 * - routes.txt -> Lignes avec codes, noms longs, couleurs hex
 * - trips.txt -> Trajets et destinations (trip_headsign)
 * - stop_times.txt -> Horaires théoriques de passage
 * - calendar.txt -> Périodes de circulation (Bleue, Orange, Verte, Grise)
 * - calendar_dates.txt -> Travaux et suppressions d'exceptions
 */
class GtfsDownloadService(
    private val database: IdelisDatabase,
    private val okHttpClient: OkHttpClient = WaybackGtfsFetcher.defaultClient(),
    private val waybackFetcher: WaybackGtfsFetcher = WaybackGtfsFetcher(okHttpClient)
) {

    companion object {
        private const val TAG = "GtfsDownloadService"
        const val DEFAULT_GTFS_ZIP_URL = "https://data.idelis.fr/api/explore/v2.1/catalog/datasets/fichier-des-donnees-theoriques-du-reseau-idelis-au-format-gtfs/exports/json/?lang=fr&timezone=Europe%2FParis"
        
        // URLs directes des autres fichiers utiles du réseau Idelis
        const val URL_PR_EXPORT = "https://data.idelis.fr/api/explore/v2.1/catalog/datasets/liste-des-pr/exports/json"
        const val URL_IDECYCLE_EXPORT = "https://data.idelis.fr/api/explore/v2.1/catalog/datasets/stations-velo-en-libre-service-idecycle/exports/json"
        const val URL_FLEET_EXPORT = "https://data.idelis.fr/api/explore/v2.1/catalog/datasets/liste-des-vehicules-du-parc-idelis/exports/json"
        const val URL_STOPS_GEOJSON = "https://data.idelis.fr/api/explore/v2.1/catalog/datasets/liste-des-points-darret-de-bus-du-reseau-idelis/exports/geojson"
    }

    /**
     * Télécharge le fichier Zip GTFS depuis l'URL spécifiée, extrait chaque table standard
     * et met à jour le référentiel Room local.
     */
    suspend fun downloadAndProcessGtfsZip(
        url: String = DEFAULT_GTFS_ZIP_URL,
        isFirstSync: Boolean = false,
        onZipIndexed: ((ByteArray, GtfsScheduleIndex.Snapshot?) -> Unit)? = null
    ): GtfsSyncReport = withContext(Dispatchers.IO) {
        val downloadedFiles = mutableListOf<String>()
        var detectedPeriod = IdelisPeriod.VERTE
        val worksList = mutableListOf<String>()

        val rawRoutes = mutableListOf<GtfsRoute>()
        val rawCalendars = mutableListOf<com.example.data.model.GtfsCalendar>()
        val rawCalendarDates = mutableListOf<com.example.data.model.GtfsCalendarDate>()
        var stopsCount = 0
        var tripsCount = 0
        var stopTimesCount = 0

        try {
            Log.d(TAG, "Téléchargement du ZIP GTFS Idelis depuis : $url (premièreSync=$isFirstSync)")
            val downloadResult = waybackFetcher.fetchGtfsZip(url, isFirstSync = isFirstSync)
            if (downloadResult.isFailure) {
                val rawErr = downloadResult.exceptionOrNull()
                val err = NetworkErrorHelper.formatError(
                    rawErr,
                    fallback = "Erreur lors du téléchargement du GTFS"
                )
                Log.w(TAG, "Échec téléchargement GTFS (direct + Wayback) : ${rawErr?.message}")
                return@withContext GtfsSyncReport(
                    success = false,
                    errorMessage = err
                )
            }
            val fetched = downloadResult.getOrThrow()
            val bytes = fetched.bytes
            val usedWayback = fetched.usedWaybackMachine
            val archiveTimestamp = fetched.archiveTimestamp
            val sourceLabel = if (usedWayback) "Wayback Machine" else "Direct"

            Log.d(TAG, "Archive reçue (${bytes.size / 1024} Ko, source=$sourceLabel). Validation et analyse...")
            val nowCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ)
            val todayStr = SimpleDateFormat("yyyyMMdd", Locale.FRANCE).apply {
                timeZone = GtfsScheduleIndex.PARIS_TZ
            }.format(nowCal.time)

            // 1. Valider et parser l'archive AVANT toute modification du cache, de l'index mémoire ou de la base Room
            ZipInputStream(ByteArrayInputStream(bytes)).use { zipStream ->
                var entry = zipStream.nextEntry
                var entryCount = 0
                while (entry != null) {
                    entryCount++
                    if (entryCount > 256) {
                        throw InvalidServerResponseException("Archive GTFS suspecte : trop d'entrées ($entryCount).")
                    }
                    val name = entry.name.substringAfterLast("/")
                    if (name.endsWith(".txt")) {
                        downloadedFiles.add(name)
                    }

                    when (name) {
                        "stops.txt" -> {
                            stopsCount = countValidCsvRows(zipStream.bufferedReader(Charsets.UTF_8), "stop_id", "stop_name")
                        }
                        "routes.txt" -> {
                            parseRoutesTxt(zipStream.bufferedReader(Charsets.UTF_8), rawRoutes)
                        }
                        "trips.txt" -> {
                            tripsCount = countValidCsvRows(zipStream.bufferedReader(Charsets.UTF_8), "trip_id", "route_id")
                        }
                        "stop_times.txt" -> {
                            stopTimesCount = countValidCsvRows(zipStream.bufferedReader(Charsets.UTF_8), "trip_id", "stop_id")
                        }
                        "calendar.txt" -> {
                            parseCalendarTxt(zipStream.bufferedReader(Charsets.UTF_8), rawCalendars)
                        }
                        "calendar_dates.txt" -> {
                            parseCalendarDatesTxt(
                                reader = zipStream.bufferedReader(Charsets.UTF_8),
                                outList = rawCalendarDates,
                                todayStr = todayStr,
                                worksOut = worksList
                            )
                        }
                    }

                    zipStream.closeEntry()
                    entry = zipStream.nextEntry
                }
            }

            if (stopsCount <= 0) {
                Log.w(TAG, "Archive GTFS rejetée (0 arrêt valide). L'ancien cache est conservé.")
                return@withContext GtfsSyncReport(
                    success = false,
                    errorMessage = "Archive GTFS invalide : aucun arrêt exploitable trouvé (ancien cache conservé).",
                    downloadedFiles = downloadedFiles,
                    sourceUsed = sourceLabel,
                    usedWaybackFallback = usedWayback,
                    archiveTimestamp = archiveTimestamp
                )
            }
            if (rawRoutes.isEmpty()) {
                Log.w(TAG, "Archive GTFS rejetée (0 ligne valide). L'ancien cache est conservé.")
                return@withContext GtfsSyncReport(
                    success = false,
                    errorMessage = "Archive GTFS invalide : aucune ligne exploitable trouvée (ancien cache conservé).",
                    downloadedFiles = downloadedFiles,
                    sourceUsed = sourceLabel,
                    usedWaybackFallback = usedWayback,
                    archiveTimestamp = archiveTimestamp
                )
            }

            val scheduleSnapshot = GtfsScheduleIndex.updateFromZipBytes(bytes, nowCal)
            // Détection de période selon les règles Idelis :
            // - Orange : Lundi au vendredi (scolaire)
            // - Bleue : Lundi au vendredi (non scolaire / vacances)
            // - Grise : Samedi
            // - Verte : Dimanche et jours fériés
            detectedPeriod = scheduleSnapshot?.activePeriod ?: GtfsScheduleIndex.detectDefaultPeriod(nowCal)

            Log.d(TAG, "Fichiers GTFS validés : ${downloadedFiles.joinToString()}")
            Log.d(TAG, "Extraits : $stopsCount arrêts, ${rawRoutes.size} lignes, $tripsCount trips, $stopTimesCount horaires")

            // 2. Mettre à jour la base Room uniquement après validation complète
            database.withTransaction {
                database.stopTimeDao().clearAllStopTimes()
                database.stopTimeDao().clearAllTrips()
                database.routeDao().clearAllRoutes()
                database.routeDao().insertRoutes(rawRoutes)
                if (rawCalendars.isNotEmpty()) {
                    database.calendarDao().clearAllCalendars()
                    database.calendarDao().insertCalendars(rawCalendars)
                }
                if (rawCalendarDates.isNotEmpty()) {
                    database.calendarDao().clearAllCalendarDates()
                    database.calendarDao().insertCalendarDates(rawCalendarDates)
                }
            }

            // 3. Remplacer le cache disque uniquement après succès complet de la validation et de la transaction
            onZipIndexed?.invoke(bytes, scheduleSnapshot)

            GtfsSyncReport(
                stopsCount = stopsCount,
                routesCount = rawRoutes.size,
                tripsCount = tripsCount,
                stopTimesCount = stopTimesCount,
                activePeriod = detectedPeriod,
                detectedWorks = worksList,
                downloadedFiles = downloadedFiles,
                success = true,
                sourceUsed = sourceLabel,
                usedWaybackFallback = usedWayback,
                archiveTimestamp = archiveTimestamp
            )
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.e(TAG, "Erreur traitement GTFS : ${e.message}", e)
            GtfsSyncReport(
                success = false,
                errorMessage = NetworkErrorHelper.formatError(
                    e,
                    fallback = "Erreur inconnue lors du traitement du GTFS"
                )
            )
        }
    }

    /**
     * Télécharge d'autres jeux de données Open Data Idelis complémentaires :
     * - Parkings Relais (P+R)
     * - Stations Vélos IdeCycle
     * - Liste des véhicules du parc
     */
    suspend fun downloadSupplementaryOpenDataFiles(): List<String> = withContext(Dispatchers.IO) {
        val results = mutableListOf<String>()
        val endpoints = listOf(
            "Parkings Relais (P+R)" to URL_PR_EXPORT,
            "Stations IdeCycle" to URL_IDECYCLE_EXPORT,
            "Véhicules du Parc" to URL_FLEET_EXPORT
        )

        for ((label, url) in endpoints) {
            try {
                val req = Request.Builder().url(url).addHeader("Accept", "application/json").build()
                okHttpClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val maxBytes = 8L * 1024L * 1024L
                        var total = 0L
                        val body = res.body
                        if (body != null) {
                            body.byteStream().use { input ->
                                val buffer = ByteArray(16 * 1024)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    total += read
                                    if (total > maxBytes) {
                                        throw InvalidServerResponseException("Réponse trop volumineuse (> 8 Mo)")
                                    }
                                }
                            }
                        }
                        results.add("$label : $total octets téléchargés")
                    } else {
                        results.add("$label : HTTP ${res.code}")
                    }
                }
            } catch (e: Exception) {
                e.rethrowIfCancellation()
                results.add("$label : ${NetworkErrorHelper.formatError(e, "Erreur réseau")}")
            }
        }
        results
    }

    private fun countValidCsvRows(
        reader: java.io.BufferedReader,
        colA: String,
        colB: String
    ): Int {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return 0
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF").lowercase(Locale.ROOT) }
        val idxA = headers.indexOf(colA)
        val idxB = headers.indexOf(colB)
        if (idxA < 0 || idxB < 0) return 0

        val minSize = maxOf(idxA, idxB)
        var count = 0
        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val parts = parseCsvLine(line)
                if (parts.size > minSize && parts[idxA].isNotBlank() && parts[idxB].isNotBlank()) {
                    count++
                }
            }
            line = reader.readLine()
        }
        return count
    }

    private fun parseRoutesTxt(reader: java.io.BufferedReader, outList: MutableList<GtfsRoute>) {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF").lowercase(Locale.ROOT) }
        val idIdx = headers.indexOf("route_id")
        val shortNameIdx = headers.indexOf("route_short_name")
        val longNameIdx = headers.indexOf("route_long_name")
        val colorIdx = headers.indexOf("route_color")
        val textColorIdx = headers.indexOf("route_text_color")

        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val parts = parseCsvLine(line)
                if (parts.size > idIdx && idIdx >= 0) {
                    val id = parts[idIdx].trim()
                    val short = if (shortNameIdx in parts.indices) parts[shortNameIdx].trim() else id
                    val long = if (longNameIdx in parts.indices) parts[longNameIdx].trim() else ""
                    val color = if (colorIdx in parts.indices && parts[colorIdx].isNotBlank()) parts[colorIdx].trim().removePrefix("#") else "009BD9"
                    val text = if (textColorIdx in parts.indices && parts[textColorIdx].isNotBlank()) parts[textColorIdx].trim().removePrefix("#") else "FFFFFF"

                    if (id.isNotBlank()) {
                        outList.add(
                            GtfsRoute(
                                routeId = id,
                                routeShortName = short.ifBlank { id },
                                routeLongName = long.ifBlank { "Ligne $short" },
                                routeColor = color,
                                routeTextColor = text
                            )
                        )
                    }
                }
            }
            line = reader.readLine()
        }
    }

    private fun parseCalendarTxt(
        reader: java.io.BufferedReader,
        outList: MutableList<com.example.data.model.GtfsCalendar>
    ) {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF").lowercase(Locale.ROOT) }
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

        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val parts = parseCsvLine(line)
                if (parts.size > serviceIdIdx && serviceIdIdx >= 0) {
                    val serviceId = parts[serviceIdIdx].trim()
                    if (serviceId.isNotBlank()) {
                        outList.add(
                            com.example.data.model.GtfsCalendar(
                                serviceId = serviceId,
                                monday = if (monIdx in parts.indices) parts[monIdx].toIntOrNull() ?: 0 else 0,
                                tuesday = if (tueIdx in parts.indices) parts[tueIdx].toIntOrNull() ?: 0 else 0,
                                wednesday = if (wedIdx in parts.indices) parts[wedIdx].toIntOrNull() ?: 0 else 0,
                                thursday = if (thuIdx in parts.indices) parts[thuIdx].toIntOrNull() ?: 0 else 0,
                                friday = if (friIdx in parts.indices) parts[friIdx].toIntOrNull() ?: 0 else 0,
                                saturday = if (satIdx in parts.indices) parts[satIdx].toIntOrNull() ?: 0 else 0,
                                sunday = if (sunIdx in parts.indices) parts[sunIdx].toIntOrNull() ?: 0 else 0,
                                startDate = if (startIdx in parts.indices) parts[startIdx].trim() else "",
                                endDate = if (endIdx in parts.indices) parts[endIdx].trim() else ""
                            )
                        )
                    }
                }
            }
            line = reader.readLine()
        }
    }

    private fun parseCalendarDatesTxt(
        reader: java.io.BufferedReader,
        outList: MutableList<com.example.data.model.GtfsCalendarDate>,
        todayStr: String,
        worksOut: MutableList<String>
    ) {
        val headerLine = reader.readLine()?.removePrefix("\uFEFF") ?: return
        val headers = parseCsvLine(headerLine).map { it.trim().removePrefix("\uFEFF").lowercase(Locale.ROOT) }
        val serviceIdIdx = headers.indexOf("service_id")
        val dateIdx = headers.indexOf("date")
        val exceptionIdx = headers.indexOf("exception_type")

        var line = reader.readLine()
        while (line != null) {
            if (line.isNotBlank()) {
                val parts = parseCsvLine(line)
                if (parts.size > maxOf(serviceIdIdx, dateIdx) && serviceIdIdx >= 0 && dateIdx >= 0) {
                    val serviceId = parts[serviceIdIdx].trim()
                    val date = parts[dateIdx].trim()
                    val exc = if (exceptionIdx in parts.indices) parts[exceptionIdx].toIntOrNull() ?: 1 else 1

                    if (serviceId.isNotBlank() && date.isNotBlank()) {
                        outList.add(
                            com.example.data.model.GtfsCalendarDate(
                                serviceId = serviceId,
                                date = date,
                                exceptionType = exc
                            )
                        )
                        if (date == todayStr && exc == 2) {
                            worksOut.add("Déviation / travaux en cours : service adapté pour $serviceId")
                        }
                    }
                }
            }
            line = reader.readLine()
        }
    }

    private fun parseCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        var inQuotes = false
        val current = StringBuilder()

        for (ch in line) {
            when {
                ch == '\"' -> inQuotes = !inQuotes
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
}
