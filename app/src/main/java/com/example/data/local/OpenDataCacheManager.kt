package com.example.data.local

import android.content.Context
import android.util.Log
import com.example.data.remote.GtfsScheduleIndex
import com.example.data.remote.OfficialRouteGtfs
import com.example.data.remote.StopServing
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Cache disque léger pour les données de référence Idelis (icônes des lignes, fiches lignes,
 * correspondances d'arrêts, fichiers GTFS utiles extraits une seule fois et snapshot binaire rapide).
 * Permet un démarrage instantané hors réseau et évite de re-télécharger ou re-décompresser ces référentiels à chaque ouverture.
 */
class OpenDataCacheManager(context: Context) {

    data class CachedEntry<T>(
        val value: T,
        val savedAtMs: Long
    ) {
        fun isFresh(ttlMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
            return savedAtMs > 0L && (nowMs - savedAtMs) in 0..ttlMs
        }
    }

    data class CachedDeparturesSnapshot(
        val stopId: String,
        val departures: List<com.example.data.model.DepartureComparison>,
        val isStopNotServed: Boolean,
        val notServedMessage: String?,
        val isTheoreticalFallback: Boolean,
        val savedAtMs: Long
    )

    private val persistentDir = File(context.applicationContext.filesDir, "idelis_opendata_cache").apply {
        if (!exists()) mkdirs()
    }
    private val legacyCacheDir = File(context.applicationContext.cacheDir, "idelis_opendata_cache")

    private val iconsFile = File(persistentDir, "line_icons_cache.json")
    private val routesFile = File(persistentDir, "official_routes_cache.json")
    private val stopsFile = File(persistentDir, "stops_by_line_cache.json")
    private val stopsBinFile = File(persistentDir, "stops_by_line_v1.bin")
    private val gtfsExtractedDir = File(persistentDir, "gtfs_extracted")
    private val gtfsZipFile = File(persistentDir, "gtfs_latest.zip")
    private val gtfsMetaFile = File(persistentDir, "gtfs_latest_meta.json")
    private val gtfsSnapshotBinFile = File(persistentDir, "gtfs_snapshot_v1.bin")
    private val lastDeparturesFile = File(persistentDir, "last_departures_cache.json")

    private fun resolveReadableFile(primary: File): File? {
        if (primary.exists() && primary.length() > 0L) return primary
        val legacy = File(legacyCacheDir, primary.name)
        return if (legacy.exists() && legacy.length() > 0L) legacy else null
    }

    companion object {
        private const val TAG = "OpenDataCacheManager"
        private const val STOPS_BIN_MAGIC = 0x53544F50 // "STOP"
        private const val STOPS_BIN_VERSION = 1
        const val DEFAULT_METADATA_TTL_MS = 24L * 60L * 60L * 1000L // 24 heures
        const val DEFAULT_DEPARTURES_CACHE_TTL_MS = 15L * 60L * 1000L // 15 minutes
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (isNull(key)) return null
        val raw = optString(key, "").trim()
        return raw.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun writeTextAtomically(target: File, content: String) {
        synchronized(this) {
            try {
                if (!persistentDir.exists()) persistentDir.mkdirs()
                val tmp = File(persistentDir, "${target.name}.tmp")
                tmp.writeText(content, Charsets.UTF_8)
                if (!tmp.renameTo(target)) {
                    target.writeText(content, Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Erreur écriture cache ${target.name} : ${e.message}")
            }
        }
    }

    fun loadLineIcons(): CachedEntry<Map<String, String>>? {
        return try {
            val file = resolveReadableFile(iconsFile) ?: return null
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val ts = root.optLong("timestamp", 0L)
            val iconsObj = root.optJSONObject("icons") ?: return null
            val map = HashMap<String, String>(iconsObj.length())
            val keys = iconsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = iconsObj.optString(k, "").trim()
                if (k.isNotBlank() && v.isNotBlank()) {
                    map[k] = v
                }
            }
            if (map.isEmpty()) null else CachedEntry(map, ts)
        } catch (e: Exception) {
            Log.w(TAG, "Erreur lecture cache icônes : ${e.message}")
            null
        }
    }

    fun saveLineIcons(icons: Map<String, String>, savedAtMs: Long = System.currentTimeMillis()) {
        if (icons.isEmpty()) return
        val iconsObj = JSONObject()
        for ((k, v) in icons) {
            iconsObj.put(k, v)
        }
        val root = JSONObject().apply {
            put("timestamp", savedAtMs)
            put("icons", iconsObj)
        }
        writeTextAtomically(iconsFile, root.toString())
    }

    fun loadOfficialRoutes(): CachedEntry<List<OfficialRouteGtfs>>? {
        return try {
            val file = resolveReadableFile(routesFile) ?: return null
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val ts = root.optLong("timestamp", 0L)
            val arr = root.optJSONArray("routes") ?: return null
            val list = ArrayList<OfficialRouteGtfs>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val lineCode = obj.optString("lineCode", "").trim()
                if (lineCode.isNotBlank()) {
                    list.add(
                        OfficialRouteGtfs(
                            lineCode = lineCode,
                            descriptif = obj.optString("descriptif", "Ligne $lineCode"),
                            descriptifParSens = obj.optNullableString("descriptifParSens"),
                            terminus1 = obj.optNullableString("terminus1"),
                            terminus2 = obj.optNullableString("terminus2"),
                            colorHex = obj.optString("colorHex", "#E50914"),
                            sens = obj.optInt("sens", 1)
                        )
                    )
                }
            }
            if (list.isEmpty()) null else CachedEntry(list, ts)
        } catch (e: Exception) {
            Log.w(TAG, "Erreur lecture cache lignes : ${e.message}")
            null
        }
    }

    fun saveOfficialRoutes(routes: List<OfficialRouteGtfs>, savedAtMs: Long = System.currentTimeMillis()) {
        if (routes.isEmpty()) return
        val arr = JSONArray()
        for (r in routes) {
            arr.put(
                JSONObject().apply {
                    put("lineCode", r.lineCode)
                    put("descriptif", r.descriptif)
                    put("descriptifParSens", r.descriptifParSens ?: JSONObject.NULL)
                    put("terminus1", r.terminus1 ?: JSONObject.NULL)
                    put("terminus2", r.terminus2 ?: JSONObject.NULL)
                    put("colorHex", r.colorHex)
                    put("sens", r.sens)
                }
            )
        }
        val root = JSONObject().apply {
            put("timestamp", savedAtMs)
            put("routes", arr)
        }
        writeTextAtomically(routesFile, root.toString())
    }

    private fun DataOutputStream.writeBinString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readBinString(): String {
        val len = readInt()
        if (len < 0 || len > 8 * 1024 * 1024) {
            throw IllegalStateException("Invalid binary string length: $len")
        }
        if (len == 0) return ""
        val bytes = ByteArray(len)
        readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    fun loadStopsByLine(): CachedEntry<List<StopServing>>? {
        loadStopsByLineBinary()?.let { return it }
        val legacy = loadStopsByLineJson() ?: return null
        // Migration silencieuse vers le format binaire rapide pour les démarrages suivants
        saveStopsByLineBinary(legacy.value, legacy.savedAtMs)
        return legacy
    }

    private fun loadStopsByLineBinary(): CachedEntry<List<StopServing>>? {
        return try {
            val file = resolveReadableFile(stopsBinFile) ?: return null
            FileInputStream(file).use { fis ->
                DataInputStream(BufferedInputStream(fis, 64 * 1024)).use { dis ->
                    val magic = dis.readInt()
                    val version = dis.readInt()
                    if (magic != STOPS_BIN_MAGIC || version != STOPS_BIN_VERSION) return null
                    val ts = dis.readLong()
                    val poolSize = dis.readInt()
                    if (poolSize < 0 || poolSize > 500_000) return null
                    val pool = Array(poolSize) { dis.readBinString() }
                    val count = dis.readInt()
                    if (count <= 0 || count > 500_000) return null
                    val list = ArrayList<StopServing>(count)
                    for (i in 0 until count) {
                        val timeo = dis.readInt()
                        val stopName = pool[dis.readInt()]
                        val poleIdx = dis.readInt()
                        val lineRef = pool[dis.readInt()]
                        val direction = pool[dis.readInt()]
                        val sens = dis.readInt()
                        val communeIdx = dis.readInt()
                        val lat = dis.readDouble()
                        val lon = dis.readDouble()
                        list.add(
                            StopServing(
                                timeo = timeo,
                                stopName = stopName,
                                pole = if (poleIdx >= 0) pool[poleIdx] else null,
                                lineRef = lineRef,
                                direction = direction,
                                sens = sens,
                                commune = if (communeIdx >= 0) pool[communeIdx] else null,
                                lat = lat,
                                lon = lon
                            )
                        )
                    }
                    if (list.isEmpty()) null else CachedEntry(list, ts)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Erreur lecture cache arrêts binaire : ${e.message}")
            null
        }
    }

    private fun loadStopsByLineJson(): CachedEntry<List<StopServing>>? {
        return try {
            val file = resolveReadableFile(stopsFile) ?: return null
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val ts = root.optLong("timestamp", 0L)
            val arr = root.optJSONArray("stops") ?: return null
            val list = ArrayList<StopServing>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val stopName = obj.optString("stopName", "").trim()
                val lineRef = obj.optString("lineRef", "").trim()
                if (stopName.isNotBlank() && lineRef.isNotBlank()) {
                    list.add(
                        StopServing(
                            timeo = obj.optInt("timeo", i + 1000),
                            stopName = stopName,
                            pole = obj.optNullableString("pole"),
                            lineRef = lineRef,
                            direction = obj.optString("direction", "Destination Idelis"),
                            sens = obj.optInt("sens", 1),
                            commune = obj.optNullableString("commune"),
                            lat = obj.optDouble("lat", 43.3000),
                            lon = obj.optDouble("lon", -0.3700)
                        )
                    )
                }
            }
            if (list.isEmpty()) null else CachedEntry(list, ts)
        } catch (e: Exception) {
            Log.w(TAG, "Erreur lecture cache arrêts : ${e.message}")
            null
        }
    }

    fun saveStopsByLine(stops: List<StopServing>, savedAtMs: Long = System.currentTimeMillis()) {
        if (stops.isEmpty()) return
        saveStopsByLineBinary(stops, savedAtMs)
    }

    private fun saveStopsByLineBinary(stops: List<StopServing>, savedAtMs: Long) {
        if (stops.isEmpty()) return
        synchronized(this) {
            try {
                if (!persistentDir.exists()) persistentDir.mkdirs()
                val poolList = ArrayList<String>(1024)
                val poolMap = HashMap<String, Int>(1024)
                fun intern(s: String): Int {
                    val existing = poolMap[s]
                    if (existing != null) return existing
                    val id = poolList.size
                    poolList.add(s)
                    poolMap[s] = id
                    return id
                }
                val records = ArrayList<IntArray>(stops.size)
                for (s in stops) {
                    records.add(
                        intArrayOf(
                            s.timeo,
                            intern(s.stopName),
                            s.pole?.let { intern(it) } ?: -1,
                            intern(s.lineRef),
                            intern(s.direction),
                            s.sens,
                            s.commune?.let { intern(it) } ?: -1
                        )
                    )
                }

                val tmp = File(persistentDir, "${stopsBinFile.name}.tmp")
                FileOutputStream(tmp).use { fos ->
                    DataOutputStream(BufferedOutputStream(fos, 64 * 1024)).use { dos ->
                        dos.writeInt(STOPS_BIN_MAGIC)
                        dos.writeInt(STOPS_BIN_VERSION)
                        dos.writeLong(savedAtMs)
                        dos.writeInt(poolList.size)
                        for (str in poolList) {
                            dos.writeBinString(str)
                        }
                        dos.writeInt(stops.size)
                        for (i in stops.indices) {
                            val r = records[i]
                            val s = stops[i]
                            dos.writeInt(r[0])
                            dos.writeInt(r[1])
                            dos.writeInt(r[2])
                            dos.writeInt(r[3])
                            dos.writeInt(r[4])
                            dos.writeInt(r[5])
                            dos.writeInt(r[6])
                            dos.writeDouble(s.lat)
                            dos.writeDouble(s.lon)
                        }
                        dos.flush()
                    }
                }
                if (!tmp.renameTo(stopsBinFile)) {
                    tmp.copyTo(stopsBinFile, overwrite = true)
                    tmp.delete()
                }
                if (stopsFile.exists()) {
                    stopsFile.delete()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Erreur sauvegarde cache arrêts binaire : ${e.message}")
            }
        }
    }

    fun loadGtfsSnapshot(expectedDateStr: String? = GtfsScheduleIndex.currentDateString()): CachedEntry<GtfsScheduleIndex.Snapshot>? {
        return try {
            val file = resolveReadableFile(gtfsSnapshotBinFile) ?: return null
            FileInputStream(file).use { fis ->
                DataInputStream(BufferedInputStream(fis, 64 * 1024)).use { dis ->
                    val ts = dis.readLong()
                    val snapshot = GtfsScheduleIndex.readSnapshotBinary(dis, expectedDateStr = expectedDateStr)
                        ?: return null
                    CachedEntry(snapshot, ts)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Erreur lecture snapshot GTFS rapide : ${e.message}")
            null
        }
    }

    fun saveGtfsSnapshot(
        snapshot: GtfsScheduleIndex.Snapshot,
        savedAtMs: Long = System.currentTimeMillis()
    ) {
        synchronized(this) {
            try {
                if (!persistentDir.exists()) persistentDir.mkdirs()
                val tmp = File(persistentDir, "${gtfsSnapshotBinFile.name}.tmp")
                FileOutputStream(tmp).use { fos ->
                    DataOutputStream(BufferedOutputStream(fos, 64 * 1024)).use { dos ->
                        dos.writeLong(savedAtMs)
                        GtfsScheduleIndex.writeSnapshotBinary(snapshot, dos)
                        dos.flush()
                    }
                }
                if (!tmp.renameTo(gtfsSnapshotBinFile)) {
                    tmp.copyTo(gtfsSnapshotBinFile, overwrite = true)
                    tmp.delete()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Erreur sauvegarde snapshot GTFS rapide : ${e.message}")
            }
        }
    }

    private fun isValidExtractedGtfsDir(dir: File): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        return File(dir, "stops.txt").let { it.exists() && it.length() > 0L } &&
            File(dir, "trips.txt").let { it.exists() && it.length() > 0L } &&
            File(dir, "stop_times.txt").let { it.exists() && it.length() > 0L }
    }

    private fun deleteLegacyGtfsZipFiles() {
        listOf(persistentDir, legacyCacheDir).forEach { dir ->
            runCatching {
                val f = File(dir, gtfsZipFile.name)
                if (f.exists()) f.delete()
            }
        }
    }

    private fun readGtfsTimestamp(fallbackMs: Long): Long {
        val metaFile = resolveReadableFile(gtfsMetaFile) ?: return fallbackMs
        return runCatching {
            JSONObject(metaFile.readText(Charsets.UTF_8)).optLong("timestamp", fallbackMs)
        }.getOrDefault(fallbackMs)
    }

    /**
     * Retourne le dossier contenant uniquement les fichiers GTFS utiles déjà décompressés.
     * Si une ancienne archive `gtfs_latest.zip` est présente, la décompresse une seule fois puis la supprime.
     */
    fun getGtfsExtractedDir(): CachedEntry<File>? {
        val direct = when {
            isValidExtractedGtfsDir(gtfsExtractedDir) -> gtfsExtractedDir
            File(legacyCacheDir, gtfsExtractedDir.name).let { isValidExtractedGtfsDir(it) } ->
                File(legacyCacheDir, gtfsExtractedDir.name)
            else -> null
        }
        if (direct != null) {
            deleteLegacyGtfsZipFiles()
            val refTime = File(direct, "stop_times.txt").lastModified()
            return CachedEntry(direct, readGtfsTimestamp(refTime))
        }

        // Migration unique d'une ancienne archive ZIP vers le dossier extrait léger
        val legacyZip = resolveReadableFile(gtfsZipFile) ?: return null
        val bytes = runCatching { legacyZip.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val ts = readGtfsTimestamp(legacyZip.lastModified())
        return if (saveGtfsFromZipBytes(bytes, ts) && isValidExtractedGtfsDir(gtfsExtractedDir)) {
            CachedEntry(gtfsExtractedDir, ts)
        } else {
            null
        }
    }

    /**
     * Décompresse l'archive GTFS en ne conservant sur disque que les 6 fichiers utiles
     * (`calendar.txt`, `calendar_dates.txt`, `routes.txt`, `stops.txt`, `trips.txt`, `stop_times.txt`),
     * puis supprime l'archive ZIP brute.
     */
    fun saveGtfsFromZipBytes(bytes: ByteArray, savedAtMs: Long = System.currentTimeMillis()): Boolean {
        if (bytes.isEmpty()) return false
        return synchronized(this) {
            val tmpDir = File(persistentDir, "${gtfsExtractedDir.name}.tmp")
            val oldDir = File(persistentDir, "${gtfsExtractedDir.name}.old")
            try {
                if (!persistentDir.exists()) persistentDir.mkdirs()
                tmpDir.deleteRecursively()
                oldDir.deleteRecursively()
                tmpDir.mkdirs()

                val buffer = ByteArray(32 * 1024)
                var usefulCount = 0
                ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val fileName = entry.name.substringAfterLast('/').lowercase(Locale.ROOT)
                            if (fileName in GtfsScheduleIndex.USEFUL_GTFS_FILES) {
                                val outFile = File(tmpDir, fileName)
                                FileOutputStream(outFile).use { fos ->
                                    BufferedOutputStream(fos, 32 * 1024).use { bos ->
                                        while (true) {
                                            val read = zis.read(buffer)
                                            if (read <= 0) break
                                            bos.write(buffer, 0, read)
                                        }
                                        bos.flush()
                                    }
                                }
                                usefulCount++
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }

                if (usefulCount == 0 || !isValidExtractedGtfsDir(tmpDir)) {
                    tmpDir.deleteRecursively()
                    return@synchronized false
                }

                if (gtfsExtractedDir.exists()) {
                    if (!gtfsExtractedDir.renameTo(oldDir)) {
                        gtfsExtractedDir.deleteRecursively()
                    }
                }
                if (!tmpDir.renameTo(gtfsExtractedDir)) {
                    tmpDir.copyRecursively(gtfsExtractedDir, overwrite = true)
                    tmpDir.deleteRecursively()
                }
                oldDir.deleteRecursively()

                val metaJson = JSONObject().apply { put("timestamp", savedAtMs) }.toString()
                gtfsMetaFile.writeText(metaJson, Charsets.UTF_8)
                deleteLegacyGtfsZipFiles()
                true
            } catch (e: Exception) {
                tmpDir.deleteRecursively()
                if (!gtfsExtractedDir.exists() && oldDir.exists()) {
                    oldDir.renameTo(gtfsExtractedDir)
                }
                Log.w(TAG, "Erreur extraction sélective GTFS : ${e.message}")
                false
            }
        }
    }

    fun loadGtfsZipBytes(): CachedEntry<ByteArray>? {
        return try {
            val file = resolveReadableFile(gtfsZipFile) ?: return null
            val bytes = file.readBytes()
            if (bytes.isEmpty()) return null
            val ts = readGtfsTimestamp(file.lastModified())
            CachedEntry(bytes, ts)
        } catch (e: Exception) {
            Log.w(TAG, "Erreur lecture cache GTFS ZIP : ${e.message}")
            null
        }
    }

    fun saveGtfsZipBytes(bytes: ByteArray, savedAtMs: Long = System.currentTimeMillis()) {
        saveGtfsFromZipBytes(bytes, savedAtMs)
    }

    fun saveDeparturesSnapshot(
        stopId: String,
        departures: List<com.example.data.model.DepartureComparison>,
        isStopNotServed: Boolean,
        notServedMessage: String?,
        isTheoreticalFallback: Boolean,
        savedAtMs: Long = System.currentTimeMillis()
    ) {
        if (stopId.isBlank()) return
        val arr = JSONArray()
        for (dep in departures.take(25)) {
            arr.put(
                JSONObject().apply {
                    put("id", dep.id)
                    put("lineRef", dep.lineRef)
                    put("lineName", dep.lineName)
                    put("destinationName", dep.destinationName)
                    put("routeColorHex", dep.routeColorHex)
                    put("routeTextColorHex", dep.routeTextColorHex)
                    put("aimed", dep.aimedDepartureTimeFormatted)
                    put("expected", dep.expectedDepartureTimeFormatted ?: JSONObject.NULL)
                    put("delayMinutes", dep.delayMinutes)
                    put("status", dep.status.name)
                    put("isRealTime", dep.isRealTime)
                    put("minutesUntilDeparture", dep.minutesUntilDeparture)
                    put("comparisonLabel", dep.comparisonLabel)
                    put("iconUrl", dep.iconUrl ?: JSONObject.NULL)
                    put("isDelayIndeterminate", dep.isDelayIndeterminate)
                    if (dep.rawDelayMinutes != null) put("rawDelayMinutes", dep.rawDelayMinutes) else put("rawDelayMinutes", JSONObject.NULL)
                    put("hasRealGtfsMatch", dep.hasRealGtfsMatch)
                }
            )
        }
        val root = JSONObject().apply {
            put("stopId", stopId)
            put("savedAtMs", savedAtMs)
            put("isStopNotServed", isStopNotServed)
            put("notServedMessage", notServedMessage ?: JSONObject.NULL)
            put("isTheoreticalFallback", isTheoreticalFallback)
            put("departures", arr)
        }
        writeTextAtomically(lastDeparturesFile, root.toString())
    }

    fun loadDeparturesSnapshot(
        stopId: String,
        maxAgeMs: Long = DEFAULT_DEPARTURES_CACHE_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): CachedDeparturesSnapshot? {
        if (stopId.isBlank()) return null
        return try {
            val file = resolveReadableFile(lastDeparturesFile) ?: return null
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val savedStopId = root.optString("stopId", "").trim()
            if (savedStopId != stopId) return null
            val savedAtMs = root.optLong("savedAtMs", 0L)
            if (savedAtMs <= 0L || (nowMs - savedAtMs) !in 0L..maxAgeMs) return null

            val elapsedMinutes = ((nowMs - savedAtMs) / 60_000L).coerceAtLeast(0L)
            val arr = root.optJSONArray("departures") ?: JSONArray()
            val list = ArrayList<com.example.data.model.DepartureComparison>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val origMins = obj.optLong("minutesUntilDeparture", -1L)
                if (origMins < 0L) continue
                val adjustedMins = origMins - elapsedMinutes
                if (adjustedMins < -1L) continue
                val statusName = obj.optString("status", com.example.data.model.DepartureStatus.ON_TIME.name)
                val status = enumValues<com.example.data.model.DepartureStatus>()
                    .firstOrNull { it.name == statusName }
                    ?: com.example.data.model.DepartureStatus.ON_TIME
                list.add(
                    com.example.data.model.DepartureComparison(
                        id = obj.optString("id", "cached_$i"),
                        lineRef = obj.optString("lineRef", ""),
                        lineName = obj.optString("lineName", ""),
                        destinationName = obj.optString("destinationName", ""),
                        routeColorHex = obj.optString("routeColorHex", "F18700"),
                        routeTextColorHex = obj.optString("routeTextColorHex", "FFFFFF"),
                        aimedDepartureTimeFormatted = obj.optString("aimed", ""),
                        expectedDepartureTimeFormatted = obj.optNullableString("expected"),
                        delayMinutes = obj.optInt("delayMinutes", 0),
                        status = status,
                        isRealTime = obj.optBoolean("isRealTime", true),
                        minutesUntilDeparture = adjustedMins.coerceAtLeast(0L),
                        comparisonLabel = obj.optString("comparisonLabel", ""),
                        iconUrl = obj.optNullableString("iconUrl"),
                        isDelayIndeterminate = obj.optBoolean("isDelayIndeterminate", false),
                        rawDelayMinutes = if (obj.isNull("rawDelayMinutes")) null else obj.optInt("rawDelayMinutes"),
                        hasRealGtfsMatch = obj.optBoolean("hasRealGtfsMatch", false)
                    )
                )
            }
            val isNotServed = root.optBoolean("isStopNotServed", false)
            if (list.isEmpty() && !isNotServed) return null
            CachedDeparturesSnapshot(
                stopId = savedStopId,
                departures = list.sortedBy { it.minutesUntilDeparture },
                isStopNotServed = isNotServed,
                notServedMessage = root.optNullableString("notServedMessage"),
                isTheoreticalFallback = root.optBoolean("isTheoreticalFallback", false),
                savedAtMs = savedAtMs
            )
        } catch (e: Exception) {
            Log.w(TAG, "Erreur lecture cache départs : ${e.message}")
            null
        }
    }

    fun clearAll() {
        synchronized(this) {
            val fileNames = listOf(
                iconsFile.name,
                routesFile.name,
                stopsFile.name,
                stopsBinFile.name,
                gtfsZipFile.name,
                gtfsMetaFile.name,
                gtfsSnapshotBinFile.name,
                lastDeparturesFile.name
            )
            val dirNames = listOf(
                gtfsExtractedDir.name,
                "${gtfsExtractedDir.name}.tmp",
                "${gtfsExtractedDir.name}.old"
            )
            listOf(persistentDir, legacyCacheDir).forEach { dir ->
                fileNames.forEach { name ->
                    try {
                        val file = File(dir, name)
                        if (file.exists()) file.delete()
                    } catch (_: Exception) {}
                }
                dirNames.forEach { name ->
                    try {
                        val subDir = File(dir, name)
                        if (subDir.exists()) subDir.deleteRecursively()
                    } catch (_: Exception) {}
                }
            }
        }
    }
}
