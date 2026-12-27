package com.example.data.remote

import android.util.Log
import com.example.BuildConfig
import com.example.data.model.BusVehicle
import com.example.data.model.GtfsStop
import com.example.data.model.IdeCycleStation
import com.example.data.model.IdelisPeriod
import com.example.data.model.ParkAndRide
import com.example.data.model.TrafficAlert
import com.example.data.remote.NetworkErrorHelper.rethrowIfCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Modèle pour une ligne officielle issue de lignes-du-reseau-idelis-gtfs.
 */
data class OfficialRouteGtfs(
    val lineCode: String,
    val descriptif: String,
    val descriptifParSens: String?,
    val terminus1: String?,
    val terminus2: String?,
    val colorHex: String,
    val sens: Int
)

/**
 * Modèle pour un passage d'une ligne à un arrêt donné
 * issu de liste-des-arrets-par-ligne-et-par-sens-du-reseau-idelis.
 */
data class StopServing(
    val timeo: Int,
    val stopName: String,
    val pole: String?,
    val lineRef: String,
    val direction: String,
    val sens: Int,
    val commune: String?,
    val lat: Double,
    val lon: Double
)

/**
 * Client pour l'API Explore v2.1 d'OpenDataSoft du portail Open Data Idelis (https://data.idelis.fr/).
 */
class IdelisExploreService(
    private val okHttpClient: OkHttpClient = defaultClient()
) {

    companion object {
        private const val TAG = "IdelisExploreService"
        const val BASE_EXPLORE_URL = "https://data.idelis.fr/api/explore/v2.1/catalog/datasets"

        const val DATASET_ROUTES_GTFS = "lignes-du-reseau-idelis-gtfs"
        const val DATASET_STOPS_BY_LINE = "liste-des-arrets-par-ligne-et-par-sens-du-reseau-idelis"
        const val DATASET_LINE_ICONS = "liste-des-icones-des-lignes"

        const val URL_GTFS_ZIP = "https://data.idelis.fr/api/explore/v2.1/catalog/datasets/fichier-des-donnees-theoriques-du-reseau-idelis-au-format-gtfs/exports/json/?lang=fr&timezone=Europe%2FParis"

        const val URL_EXPORTS_ROUTES = "$BASE_EXPLORE_URL/$DATASET_ROUTES_GTFS/exports/json"
        const val URL_EXPORTS_STOPS = "$BASE_EXPLORE_URL/$DATASET_STOPS_BY_LINE/exports/json"
        const val URL_EXPORTS_ICONS = "$BASE_EXPLORE_URL/$DATASET_LINE_ICONS/exports/json/?lang=fr&timezone=Europe%2FParis"
        const val URL_EXPORTS_PR = "$BASE_EXPLORE_URL/liste-des-pr/exports/json"
        const val URL_EXPORTS_IDECYCLE = "$BASE_EXPLORE_URL/stations-velo-en-libre-service-idecycle/exports/json"
        const val URL_EXPORTS_FLEET = "$BASE_EXPLORE_URL/liste-des-vehicules-du-parc-idelis/exports/json"
        private const val MAX_JSON_RESPONSE_BYTES = 16L * 1024L * 1024L // 16 Mo max

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }

    private val waybackGtfsFetcher = WaybackGtfsFetcher(okHttpClient)

    private fun JSONObject.optNullableString(key: String): String? {
        if (isNull(key)) return null
        val value = optString(key, "").trim()
        return value.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun extractLatLon(obj: JSONObject): Pair<Double, Double> {
        var lat = obj.optDouble("latitude", Double.NaN).takeIf { !it.isNaN() }
        var lon = obj.optDouble("longitude", Double.NaN).takeIf { !it.isNaN() }

        if (lat == null || lon == null) {
            val geoPointObj = obj.optJSONObject("geo_point_2d")
            if (geoPointObj != null) {
                lat = lat ?: geoPointObj.optDouble("lat", Double.NaN).takeIf { !it.isNaN() }
                lon = lon ?: geoPointObj.optDouble("lon", Double.NaN).takeIf { !it.isNaN() }
            } else {
                val geoPointArr = obj.optJSONArray("geo_point_2d")
                if (geoPointArr != null && geoPointArr.length() >= 2) {
                    val a0 = geoPointArr.optDouble(0, Double.NaN)
                    val a1 = geoPointArr.optDouble(1, Double.NaN)
                    if (!a0.isNaN() && !a1.isNaN()) {
                        lat = lat ?: a0
                        lon = lon ?: a1
                    }
                }
            }
        }

        if (lat == null || lon == null) {
            val coords = obj.optJSONObject("geometry")?.optJSONArray("coordinates")
            if (coords != null && coords.length() >= 2) {
                val cLon = coords.optDouble(0, Double.NaN)
                val cLat = coords.optDouble(1, Double.NaN)
                if (!cLat.isNaN() && !cLon.isNaN()) {
                    lat = lat ?: cLat
                    lon = lon ?: cLon
                }
            }
        }

        val validLat = lat?.takeIf { it in -90.0..90.0 } ?: 0.0
        val validLon = lon?.takeIf { it in -180.0..180.0 } ?: 0.0
        return if (validLat != 0.0 && validLon != 0.0) validLat to validLon else 0.0 to 0.0
    }

    private fun readBoundedBodyString(body: okhttp3.ResponseBody?, maxBytes: Long = MAX_JSON_RESPONSE_BYTES): String {
        if (body == null) return ""
        val declaredLength = body.contentLength()
        if (declaredLength > maxBytes) {
            throw InvalidServerResponseException("Réponse Open Data trop volumineuse (${declaredLength / 1024} Ko > ${maxBytes / 1024} Ko).")
        }
        val out = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw InvalidServerResponseException("Réponse Open Data dépassant la taille maximale autorisée (${maxBytes / (1024 * 1024)} Mo).")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun parseRecordsArray(jsonString: String): JSONArray {
        val trimmed = jsonString.trim().removePrefix("\uFEFF").trim()
        return when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("results") ?: JSONArray()
            else -> JSONArray()
        }
    }

    private suspend fun executeGetJsonWithRetry(request: Request): String {
        var lastError: IOException? = null
        for (attempt in 0..1) {
            try {
                val body = okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw HttpStatusException(response.code, response.message)
                    }
                    readBoundedBodyString(response.body)
                }
                if (body.isBlank()) {
                    throw InvalidServerResponseException("Réponse JSON vide reçue de data.idelis.fr")
                }
                return body
            } catch (e: HttpStatusException) {
                throw e
            } catch (e: InvalidServerResponseException) {
                throw e
            } catch (e: IOException) {
                lastError = e
                if (attempt == 0) {
                    delay(200L)
                }
            }
        }
        throw lastError ?: IOException("Erreur réseau inconnue")
    }

    /**
     * Télécharge les lignes du réseau avec descriptifs officiels, terminus et couleurs :
     * URL : https://data.idelis.fr/api/explore/v2.1/catalog/datasets/lignes-du-reseau-idelis-gtfs/exports/json
     */
    suspend fun downloadOfficialRoutesGtfs(): Result<List<OfficialRouteGtfs>> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(URL_EXPORTS_ROUTES)
            .addHeader("Accept", "application/json")
            .addHeader("User-Agent", "IdelisPauInfo-Android/${BuildConfig.VERSION_NAME}")
            .build()

        try {
            Log.d(TAG, "Téléchargement lignes GTFS : $URL_EXPORTS_ROUTES")
            val jsonString = executeGetJsonWithRetry(request)

            val list = mutableListOf<OfficialRouteGtfs>()
            val trimmed = jsonString.trim().removePrefix("\uFEFF").trim()
            val jsonArray = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("results") ?: JSONArray()
                else -> JSONArray()
            }

            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.optJSONObject(i) ?: continue
                val lineCode = (obj.optNullableString("ndeg_de_ligne")
                    ?: obj.optNullableString("ligne")
                    ?: obj.optNullableString("route_short_name")
                    ?: "").trim()
                if (lineCode.isNotBlank()) {
                    list.add(
                        OfficialRouteGtfs(
                            lineCode = lineCode,
                            descriptif = obj.optNullableString("descriptif") ?: "Ligne $lineCode",
                            descriptifParSens = obj.optNullableString("descriptif_par_sens"),
                            terminus1 = obj.optNullableString("terminus_1"),
                            terminus2 = obj.optNullableString("terminus_2"),
                            colorHex = obj.optNullableString("couleur_hexa")
                                ?: obj.optNullableString("couleur_de_ligne")
                                ?: "#E50914",
                            sens = obj.optInt("sens", 1)
                        )
                    )
                }
            }

            Log.d(TAG, "${list.size} lignes GTFS officielles récupérées")
            Result.success(list)
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.w(TAG, "Erreur téléchargement lignes GTFS : ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Télécharge les arrêts avec lignes et directions exactes :
     * URL : https://data.idelis.fr/api/explore/v2.1/catalog/datasets/liste-des-arrets-par-ligne-et-par-sens-du-reseau-idelis/exports/json
     */
    suspend fun downloadStopsByLineAndDirection(): Result<List<StopServing>> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(URL_EXPORTS_STOPS)
            .addHeader("Accept", "application/json")
            .addHeader("User-Agent", "IdelisPauInfo-Android/${BuildConfig.VERSION_NAME}")
            .build()

        try {
            Log.d(TAG, "Téléchargement arrêts et sens : $URL_EXPORTS_STOPS")
            val jsonString = executeGetJsonWithRetry(request)

            val list = mutableListOf<StopServing>()
            val trimmed = jsonString.trim().removePrefix("\uFEFF").trim()
            val jsonArray = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("results") ?: JSONArray()
                else -> JSONArray()
            }

            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.optJSONObject(i) ?: continue
                val stopName = (obj.optNullableString("libelle")
                    ?: obj.optNullableString("nom")
                    ?: obj.optNullableString("nom_arret")
                    ?: "").trim()
                val lineRef = (obj.optNullableString("ligne")
                    ?: obj.optNullableString("ndeg_de_ligne")
                    ?: obj.optNullableString("numero_ligne")
                    ?: obj.optNullableString("line")
                    ?: "").trim()
                val direction = (obj.optNullableString("direction")
                    ?: obj.optNullableString("destination")
                    ?: "").trim()
                val (lat, lon) = extractLatLon(obj)

                if (stopName.isNotBlank() && lineRef.isNotBlank()) {
                    list.add(
                        StopServing(
                            timeo = obj.optInt("timeo", i + 1000),
                            stopName = stopName,
                            pole = obj.optNullableString("pole"),
                            lineRef = lineRef,
                            direction = if (direction.isNotBlank()) direction else "Destination Idelis",
                            sens = obj.optInt("sens", 1),
                            commune = obj.optNullableString("communes")
                                ?: obj.optNullableString("commune")
                                ?: obj.optNullableString("code_commune"),
                            lat = lat,
                            lon = lon
                        )
                    )
                }
            }

            Log.d(TAG, "${list.size} correspondances arrêts/lignes récupérées")
            Result.success(list)
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.w(TAG, "Erreur téléchargement arrêts par sens : ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Télécharge les icônes officielles des lignes :
     * URL : https://data.idelis.fr/api/explore/v2.1/catalog/datasets/liste-des-icones-des-lignes/exports/json/?lang=fr&timezone=Europe%2FParis
     */
    suspend fun downloadLineIcons(): Result<Map<String, String>> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(URL_EXPORTS_ICONS)
            .addHeader("Accept", "application/json")
            .addHeader("User-Agent", "IdelisPauInfo-Android/${BuildConfig.VERSION_NAME}")
            .build()

        try {
            Log.d(TAG, "Téléchargement icônes : $URL_EXPORTS_ICONS")
            val jsonString = executeGetJsonWithRetry(request)

            val trimmed = jsonString.trim().removePrefix("\uFEFF").trim()
            val jsonArray = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("results") ?: JSONArray()
                else -> JSONArray()
            }

            val iconsMap = mutableMapOf<String, String>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.optJSONObject(i) ?: continue
                val rawLineCode = obj.optString("ligne", "").trim()
                val fileObj = obj.optJSONObject("fichier_png")
                val rawUrl = fileObj?.optNullableString("url")
                val iconUrl = when {
                    rawUrl == null -> null
                    rawUrl.startsWith("http://", ignoreCase = true) || rawUrl.startsWith("https://", ignoreCase = true) -> rawUrl
                    rawUrl.startsWith("//") -> "https:$rawUrl"
                    rawUrl.startsWith("/") -> "https://data.idelis.fr$rawUrl"
                    else -> null
                }
                if (rawLineCode.isNotBlank() && !iconUrl.isNullOrBlank()) {
                    val upperRaw = rawLineCode.uppercase(Locale.ROOT)
                    val cleanCode = upperRaw
                        .removePrefix("LIGNE ")
                        .removePrefix("CHRONOBUS ")
                        .removePrefix("TEMPORIS ")
                        .trim()
                    iconsMap[upperRaw] = iconUrl
                    if (cleanCode.isNotBlank()) {
                        iconsMap[cleanCode] = iconUrl
                        val strippedZeros = cleanCode.trimStart('0')
                        if (strippedZeros.isNotBlank() && strippedZeros != cleanCode && cleanCode.all { it.isDigit() }) {
                            if (!iconsMap.containsKey(strippedZeros)) {
                                iconsMap[strippedZeros] = iconUrl
                            }
                        }
                        when (cleanCode) {
                            "FÉBUS", "FEBUS" -> if (!iconsMap.containsKey("F")) iconsMap["F"] = iconUrl
                            "F" -> {
                                if (!iconsMap.containsKey("FÉBUS")) iconsMap["FÉBUS"] = iconUrl
                                if (!iconsMap.containsKey("FEBUS")) iconsMap["FEBUS"] = iconUrl
                            }
                            "COX", "COXITIS" -> if (!iconsMap.containsKey("COXI")) iconsMap["COXI"] = iconUrl
                            "COXI" -> {
                                if (!iconsMap.containsKey("COX")) iconsMap["COX"] = iconUrl
                                if (!iconsMap.containsKey("COXITIS")) iconsMap["COXITIS"] = iconUrl
                            }
                        }
                        if (GtfsScheduleIndex.isOvaligneLineCode(cleanCode)) {
                            listOf("OVALIGNE", "OVALIG", "OVAL", "OVA", "OV").forEach { alias ->
                                if (!iconsMap.containsKey(alias)) iconsMap[alias] = iconUrl
                            }
                        }
                    }
                }
            }

            iconsMap["COXI"] = com.example.data.repository.IdelisRepository.COXI_OFFICIAL_ICON_URL
            iconsMap["COX"] = com.example.data.repository.IdelisRepository.COXI_OFFICIAL_ICON_URL
            iconsMap["COXITIS"] = com.example.data.repository.IdelisRepository.COXI_OFFICIAL_ICON_URL

            Log.d(TAG, "${iconsMap.size} icônes de lignes enregistrées")
            Result.success(iconsMap)
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.w(TAG, "Erreur téléchargement icônes : ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Télécharge les vrais Parkings-Relais (P+R) depuis OpenDataSoft Idelis.
     * En cas d'indisponibilité ou d'export vide, renvoie une erreur ou une liste vide (jamais de données fictives).
     */
    suspend fun fetchParkAndRide(): Result<List<ParkAndRide>> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(URL_EXPORTS_PR)
            .addHeader("Accept", "application/json")
            .addHeader("User-Agent", "IdelisPauInfo-Android/${BuildConfig.VERSION_NAME}")
            .build()

        try {
            val jsonString = executeGetJsonWithRetry(request)
            val jsonArray = parseRecordsArray(jsonString)
            val list = mutableListOf<ParkAndRide>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.optJSONObject(i) ?: continue
                val name = (obj.optNullableString("nom")
                    ?: obj.optNullableString("libelle")
                    ?: obj.optNullableString("name")
                    ?: obj.optNullableString("parking")
                    ?: continue)
                val id = obj.optNullableString("id")
                    ?: obj.optNullableString("code")
                    ?: obj.optNullableString("identifiant")
                    ?: "PR_${i + 1}"
                val commune = obj.optNullableString("commune")
                    ?: obj.optNullableString("communes")
                    ?: obj.optNullableString("ville")
                    ?: "Agglomération de Pau"
                val capacity = obj.optInt("nb_places", obj.optInt("capacite", obj.optInt("capacity", 0))).coerceAtLeast(0)
                val linesRaw = obj.optNullableString("lignes")
                    ?: obj.optNullableString("lignes_connectees")
                    ?: obj.optNullableString("ligne")
                val connectedLines = linesRaw
                    ?.split(",", ";", "/", " ")
                    ?.map { it.trim() }
                    ?.filter { it.isNotBlank() }
                    ?.distinct()
                    .orEmpty()
                val address = obj.optNullableString("adresse")
                    ?: obj.optNullableString("address")
                    ?: obj.optNullableString("localisation")
                val freeFlag = when {
                    obj.has("gratuit") && !obj.isNull("gratuit") -> {
                        val raw = obj.optString("gratuit", "").trim().lowercase(Locale.ROOT)
                        raw == "true" || raw == "oui" || raw == "1"
                    }
                    else -> true
                }
                list.add(
                    ParkAndRide(
                        id = id,
                        name = name,
                        commune = commune,
                        capacity = capacity,
                        connectedLines = connectedLines,
                        address = address,
                        isFreeWithTicket = freeFlag
                    )
                )
            }
            Log.d(TAG, "${list.size} parking(s)-relais réels récupérés")
            Result.success(list)
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.w(TAG, "Parkings-relais indisponibles : ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Télécharge les vraies stations vélos IdéCycle depuis OpenDataSoft Idelis.
     * En cas d'indisponibilité, renvoie une erreur explicite (jamais de données fictives).
     */
    suspend fun fetchIdeCycleStations(): Result<List<IdeCycleStation>> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(URL_EXPORTS_IDECYCLE)
            .addHeader("Accept", "application/json")
            .addHeader("User-Agent", "IdelisPauInfo-Android/${BuildConfig.VERSION_NAME}")
            .build()

        try {
            val jsonString = executeGetJsonWithRetry(request)
            val jsonArray = parseRecordsArray(jsonString)
            val list = mutableListOf<IdeCycleStation>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.optJSONObject(i) ?: continue
                val name = (obj.optNullableString("nom")
                    ?: obj.optNullableString("nom_station")
                    ?: obj.optNullableString("libelle")
                    ?: obj.optNullableString("name")
                    ?: continue)
                val id = obj.optNullableString("id")
                    ?: obj.optNullableString("code")
                    ?: obj.optNullableString("numero")
                    ?: "CYC_${i + 1}"
                val commune = obj.optNullableString("commune")
                    ?: obj.optNullableString("communes")
                    ?: obj.optNullableString("ville")
                    ?: "Agglomération de Pau"
                val totalCapacity = obj.optInt(
                    "capacite",
                    obj.optInt("nb_places", obj.optInt("nombre_emplacements", 0))
                ).coerceAtLeast(0)
                val availableBikes = obj.optInt(
                    "velos_disponibles",
                    obj.optInt("nb_velos_disponibles", obj.optInt("available_bikes", 0))
                ).coerceAtLeast(0)
                val availableDocks = obj.optInt(
                    "places_disponibles",
                    obj.optInt(
                        "nb_places_disponibles",
                        obj.optInt("available_docks", (totalCapacity - availableBikes).coerceAtLeast(0))
                    )
                ).coerceAtLeast(0)
                val address = obj.optNullableString("adresse")
                    ?: obj.optNullableString("address")
                list.add(
                    IdeCycleStation(
                        id = id,
                        name = name,
                        commune = commune,
                        totalCapacity = totalCapacity,
                        availableBikes = availableBikes,
                        availableDocks = availableDocks,
                        address = address
                    )
                )
            }
            Log.d(TAG, "${list.size} station(s) IdéCycle réelles récupérées")
            Result.success(list)
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.w(TAG, "Stations IdéCycle indisponibles : ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Télécharge la vraie liste des véhicules du parc depuis OpenDataSoft Idelis.
     * Les champs temps réel absents de l'export statique restent vides/0 (jamais de valeurs simulées).
     */
    suspend fun fetchFleetVehicles(): Result<List<BusVehicle>> = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(URL_EXPORTS_FLEET)
            .addHeader("Accept", "application/json")
            .addHeader("User-Agent", "IdelisPauInfo-Android/${BuildConfig.VERSION_NAME}")
            .build()

        try {
            val jsonString = executeGetJsonWithRetry(request)
            val jsonArray = parseRecordsArray(jsonString)
            val list = mutableListOf<BusVehicle>()
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.optJSONObject(i) ?: continue
                val vehicleId = (obj.optNullableString("numero_parc")
                    ?: obj.optNullableString("n_parc")
                    ?: obj.optNullableString("id")
                    ?: obj.optNullableString("immatriculation")
                    ?: obj.optNullableString("numero")
                    ?: continue)
                val lineRef = obj.optNullableString("ligne")
                    ?: obj.optNullableString("ndeg_de_ligne")
                    ?: ""
                val lineName = if (lineRef.isNotBlank()) "Ligne $lineRef" else "Indisponible"
                val model = listOfNotNull(
                    obj.optNullableString("marque"),
                    obj.optNullableString("modele")
                ).joinToString(" ").ifBlank {
                    obj.optNullableString("type_vehicule") ?: "Indisponible"
                }
                val energy = obj.optNullableString("energie")
                    ?: obj.optNullableString("motorisation")
                    ?: obj.optNullableString("carburant")
                    ?: "Indisponible"
                list.add(
                    BusVehicle(
                        vehicleId = vehicleId,
                        lineRef = lineRef,
                        lineName = lineName,
                        destination = obj.optNullableString("destination") ?: "",
                        modelType = model,
                        energyType = energy,
                        delayMinutes = 0,
                        speedKmh = 0,
                        lastStopPassed = ""
                    )
                )
            }
            Log.d(TAG, "${list.size} véhicule(s) réels du parc récupérés")
            Result.success(list)
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.w(TAG, "Flotte de véhicules indisponible : ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Aucune alerte fictive : les alertes en direct proviennent exclusivement d'IdelisWebScraperService.
     */
    fun getTrafficAlerts(): List<TrafficAlert> = emptyList()

    /**
     * Télécharge le GTFS complet (https://data.idelis.fr/api/explore/v2.1/catalog/datasets/fichier-des-donnees-theoriques-du-reseau-idelis-au-format-gtfs/exports/json/?lang=fr&timezone=Europe%2FParis)
     * et analyse calendar.txt et calendar_dates.txt pour déterminer la période actuelle
     * (Bleue, Orange, Verte, Grise) ainsi que les travaux ou perturbations du jour.
     */
    suspend fun downloadGtfsZipAndDetectPeriod(): Result<Pair<IdelisPeriod, List<String>>> = withContext(Dispatchers.IO) {
        val nowCal = Calendar.getInstance(GtfsScheduleIndex.PARIS_TZ)
        var detectedPeriod = GtfsScheduleIndex.detectDefaultPeriod(nowCal)
        val worksNotes = mutableListOf<String>()

        try {
            val fetchResult = waybackGtfsFetcher.fetchGtfsZip(URL_GTFS_ZIP)
            if (fetchResult.isFailure) {
                return@withContext Result.failure(
                    fetchResult.exceptionOrNull()
                        ?: InvalidServerResponseException("Impossible de télécharger l'archive GTFS.")
                )
            }
            val bytes = fetchResult.getOrNull()?.bytes
            if (bytes == null || bytes.isEmpty()) {
                return@withContext Result.failure(InvalidServerResponseException("Archive GTFS reçue vide."))
            }
            val snapshot = GtfsScheduleIndex.updateFromZipBytes(bytes, nowCal)
                ?: return@withContext Result.failure(InvalidServerResponseException("Archive GTFS invalide ou illisible."))
            detectedPeriod = snapshot.activePeriod
            worksNotes.addAll(snapshot.worksNotes)
            Result.success(Pair(detectedPeriod, worksNotes))
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            Log.w(TAG, "Erreur lecture GTFS Zip : ${e.message}")
            Result.failure(e)
        }
    }
}
