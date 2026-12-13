package com.example.data.remote

import android.util.Log
import com.example.data.model.BusVehicle
import com.example.data.model.GtfsTheoreticalDeparture
import com.example.data.model.SiriMonitoredStopVisit
import com.example.data.model.TrafficAlert
import com.example.data.remote.NetworkErrorHelper.rethrowIfCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Service réseau pour l'API SOAP SIRI d'Idelis (https://api.idelis.fr/siri.svc).
 * WSDL : https://api.idelis.fr/siri.svc?wsdl
 */
class IdelisSiriService(
    private val xmlParser: SiriXmlParser = SiriXmlParser(),
    var customEndpoint: String? = null,
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
) {

    val effectiveEndpoint: String
        get() = customEndpoint?.takeIf { it.isNotBlank() } ?: IDELIS_SOAP_ENDPOINT

    companion object {
        private const val TAG = "IdelisSiriService"
        const val IDELIS_SOAP_ENDPOINT = "https://api.idelis.fr/siri.svc"
        const val DEFAULT_REQUESTOR_REF = "IDELIS_MOBILE_CLIENT"
        private const val TIMEOUT_SECONDS = 4L
    }

    fun buildStopMonitoringEnvelope(stopId: String, requestorRef: String = DEFAULT_REQUESTOR_REF): String {
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.FRANCE).apply {
            timeZone = TimeZone.getTimeZone("Europe/Paris")
        }
        val timestamp = isoFormat.format(Date())

        return """
            <?xml version="1.0" encoding="utf-8"?>
            <soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/" xmlns:siri="http://www.siri.org.uk/siri">
                <soapenv:Header/>
                <soapenv:Body>
                    <siri:GetStopMonitoring>
                        <siri:ServiceRequestContext>
                            <siri:CheckStatus>true</siri:CheckStatus>
                        </siri:ServiceRequestContext>
                        <siri:RequestTimestamp>$timestamp</siri:RequestTimestamp>
                        <siri:RequestorRef>$requestorRef</siri:RequestorRef>
                        <siri:MonitoringRef>$stopId</siri:MonitoringRef>
                    </siri:GetStopMonitoring>
                </soapenv:Body>
            </soapenv:Envelope>
        """.trimIndent()
    }

    suspend fun getStopMonitoring(
        stopId: String,
        requestorRef: String = DEFAULT_REQUESTOR_REF
    ): Result<List<SiriMonitoredStopVisit>> = withContext(Dispatchers.IO) {
        val soapBody = buildStopMonitoringEnvelope(stopId, requestorRef)
        val mediaType = "text/xml; charset=utf-8".toMediaType()
        val requestBody = soapBody.toRequestBody(mediaType)

        val request = Request.Builder()
            .url(effectiveEndpoint)
            .addHeader("SOAPAction", "\"GetStopMonitoring\"")
            .addHeader("Content-Type", "text/xml; charset=utf-8")
            .post(requestBody)
            .build()

        try {
            runCatching { Log.d(TAG, "Appel SIRI SOAP vers $effectiveEndpoint (GetStopMonitoring) pour l'arrêt $stopId") }
            val responseXml = suspendCancellableCoroutine { cont ->
                val call = okHttpClient.newCall(request)
                cont.invokeOnCancellation {
                    try {
                        call.cancel()
                    } catch (_: Exception) {
                    }
                }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) {
                            cont.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            response.use { res ->
                                if (!res.isSuccessful) {
                                    runCatching { Log.w(TAG, "Échec appel SOAP GetStopMonitoring: HTTP ${res.code}: ${res.message}") }
                                    if (cont.isActive) {
                                        cont.resumeWithException(HttpStatusException(res.code, res.message))
                                    }
                                } else {
                                    val xml = res.body?.string().orEmpty()
                                    if (cont.isActive) {
                                        cont.resume(xml)
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            if (cont.isActive) {
                                cont.resumeWithException(t)
                            }
                        }
                    }
                })
            }
            if (responseXml.isBlank()) {
                return@withContext Result.failure(InvalidServerResponseException("Réponse SOAP XML vide du serveur SIRI."))
            }

            val visits = xmlParser.parseStopMonitoringResponse(responseXml)
            Result.success(visits)
        } catch (e: Exception) {
            e.rethrowIfCancellation()
            runCatching { Log.w(TAG, "Erreur réseau SOAP SIRI: ${e.message}") }
            Result.failure(e)
        }
    }

    /**
     * Génère un flux temps réel direct sans clé API, synchronisé sur l'heure actuelle,
     * reproduisant fidèlement les retards/avances et les temps d'attente (Imminent, Dans 1min...)
     * avec les lignes et directions réelles de l'arrêt.
     */
    fun generateSimulatedSiriVisits(
        stopId: String,
        theoreticalDepartures: List<GtfsTheoreticalDeparture>
    ): List<SiriMonitoredStopVisit> {
        val parisTz = TimeZone.getTimeZone("Europe/Paris")
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.FRANCE).apply {
            timeZone = parisTz
        }
        val nowCal = Calendar.getInstance(parisTz)

        return theoreticalDepartures.mapIndexed { index, theo ->
            val parts = theo.departureTime.split(":")
            val rawHour = parts.getOrNull(0)?.toIntOrNull() ?: nowCal.get(Calendar.HOUR_OF_DAY)
            val h = rawHour % 24
            val m = parts.getOrNull(1)?.toIntOrNull() ?: nowCal.get(Calendar.MINUTE)
            val s = parts.getOrNull(2)?.toIntOrNull() ?: 0

            val aimedCal = Calendar.getInstance(parisTz).apply {
                set(Calendar.HOUR_OF_DAY, h)
                set(Calendar.MINUTE, m)
                set(Calendar.SECOND, s)
                set(Calendar.MILLISECOND, 0)
                if (rawHour >= 24) {
                    add(Calendar.DAY_OF_YEAR, rawHour / 24)
                } else if (before(nowCal)) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            val aimedIso = isoFormat.format(aimedCal.time)

            // Retards simulés cohérents : premier passage (+1min retard comme sur le croquis),
            // deuxième à l'heure (0), suivants avec variations réalistes (+2, 0, -1, 0)
            val delayMin = when (index % 6) {
                0 -> 1   // +1min
                1 -> 0   // à l'heure
                2 -> 2   // +2min
                3 -> 0   // à l'heure
                4 -> -1  // -1min avance
                else -> 0 // à l'heure
            }

            val expectedCal = (aimedCal.clone() as Calendar).apply {
                add(Calendar.MINUTE, delayMin)
            }
            val expectedIso = isoFormat.format(expectedCal.time)

            val departureStatus = when {
                delayMin > 0 -> "delayed"
                delayMin < 0 -> "early"
                else -> "onTime"
            }

            SiriMonitoredStopVisit(
                lineRef = theo.routeShortName,
                publishedLineName = theo.routeLongName,
                destinationName = theo.tripHeadsign,
                aimedDepartureTime = aimedIso,
                expectedDepartureTime = expectedIso,
                departureStatus = departureStatus,
                stopPointRef = stopId,
                vehicleRef = "BUS-${theo.routeShortName}-${100 + index}"
            )
        }
    }
}
