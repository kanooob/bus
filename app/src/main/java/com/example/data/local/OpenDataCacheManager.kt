package com.example.data.local

import android.content.Context
import android.util.Log
import com.example.data.remote.OfficialRouteGtfs
import com.example.data.remote.StopServing
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Cache disque léger pour les données de référence Idelis (icônes des lignes, fiches lignes,
 * correspondances d'arrêts et archive GTFS ZIP).
 * Permet un démarrage instantané hors réseau et évite de re-télécharger ces référentiels à chaque ouverture.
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
    private val gtfsZipFile = File(persistentDir, "gtfs_latest.zip")
    private val gtfsMetaFile = File(persistentDir, "gtfs_latest_meta.json")
    private val lastDeparturesFile = File(persistentDir, "last_departures_cache.json")

    private fun resolveReadableFile(primary: File): File? {
        if (primary.exists() && primary.length() > 0L) return primary
        val legacy = File(legacyCacheDir, primary.name)
        return if (legacy.exists() && legacy.length() > 0L) legacy else null
    }

    companion object {
        private const val TAG = "OpenDataCacheManager"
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

    fun loadStopsByLine(): CachedEntry<List<StopServing>>? {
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
        val arr = JSONArray()
        for (s in stops) {
            arr.put(
                JSONObject().apply {
                    put("timeo", s.timeo)
                    put("stopName", s.stopName)
                    put("pole", s.pole ?: JSONObject.NULL)
                    put("lineRef", s.lineRef)
                    put("direction", s.direction)
                    put("sens", s.sens)
                    put("commune", s.commune ?: JSONObject.NULL)
                    put("lat", s.lat)
                    put("lon", s.lon)
                }
            )
        }
        val root = JSONObject().apply {
            put("timestamp", savedAtMs)
            put("stops", arr)
        }
        writeTextAtomically(stopsFile, root.toString())
    }

    fun loadGtfsZipBytes(): CachedEntry<ByteArray>? {
        return try {
            val file = resolveReadableFile(gtfsZipFile) ?: return null
            val bytes = file.readBytes()
            if (bytes.isEmpty()) return null
            val metaFile = resolveReadableFile(gtfsMetaFile)
            val ts = if (metaFile != null) {
                JSONObject(metaFile.readText(Charsets.UTF_8)).optLong("timestamp", file.lastModified())
            } else {
                file.lastModified()
            }
            CachedEntry(bytes, ts)
        } catch (e: Exception) {
            Log.w(TAG, "Erreur lecture cache GTFS ZIP : ${e.message}")
            null
        }
    }

    fun saveGtfsZipBytes(bytes: ByteArray, savedAtMs: Long = System.currentTimeMillis()) {
        if (bytes.isEmpty()) return
        synchronized(this) {
            try {
                if (!persistentDir.exists()) persistentDir.mkdirs()
                val tmp = File(persistentDir, "${gtfsZipFile.name}.tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(gtfsZipFile)) {
                    gtfsZipFile.writeBytes(bytes)
                    tmp.delete()
                }
                val metaJson = JSONObject().apply { put("timestamp", savedAtMs) }.toString()
                gtfsMetaFile.writeText(metaJson, Charsets.UTF_8)
            } catch (e: Exception) {
                Log.w(TAG, "Erreur sauvegarde cache GTFS ZIP : ${e.message}")
            }
        }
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
                gtfsZipFile.name,
                gtfsMetaFile.name,
                lastDeparturesFile.name
            )
            listOf(persistentDir, legacyCacheDir).forEach { dir ->
                fileNames.forEach { name ->
                    try {
                        val file = File(dir, name)
                        if (file.exists()) file.delete()
                    } catch (_: Exception) {}
                }
            }
        }
    }
}
