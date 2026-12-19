package com.example

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.SystemClock
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.IdelisDatabase
import com.example.data.model.GtfsRoute
import com.example.data.remote.GitHubReleaseInfo
import com.example.data.remote.GitHubUpdaterService
import com.example.data.remote.GtfsDownloadService
import com.example.data.remote.IdelisExploreService
import com.example.data.remote.IdelisSiriService
import com.example.data.remote.IdelisWebScraperService
import com.example.data.remote.LocationFreshnessHelper
import com.example.data.remote.WaybackGtfsFetcher
import com.example.ui.widget.IdelisAppWidgetProvider
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HardeningVerificationTest {

    private fun buildZip(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun httpClientReturning(code: Int, body: String, redirectLocation: String? = null): OkHttpClient {
        return OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val builder = Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "ERR")
                    .body(body.toResponseBody(null))
                if (redirectLocation != null) {
                    builder.header("Location", redirectLocation)
                }
                val response = builder.build()
                val location = response.header("Location")
                if (response.isRedirect && !location.isNullOrBlank()) {
                    val fromHttps = response.request.url.isHttps
                    val resolved = response.request.url.resolve(location)
                    if (fromHttps && (resolved == null || !resolved.isHttps)) {
                        response.close()
                        throw SecurityException("Redirection HTTPS vers HTTP refusée")
                    }
                }
                response
            }
            .build()
    }

    @Test
    fun `explore service returns failure when remote unavailable instead of fake data`() = runTest {
        val failingClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("down".toResponseBody(null))
                    .build()
            }
            .build()

        val service = IdelisExploreService(failingClient)
        assertTrue(service.fetchParkAndRide().isFailure)
        assertTrue(service.fetchIdeCycleStations().isFailure)
        assertTrue(service.fetchFleetVehicles().isFailure)
        assertTrue(service.getTrafficAlerts().isEmpty())
    }

    @Test
    fun `explore service parses real open data exports`() = runTest {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val json = when {
                    url.contains("liste-des-pr") ->
                        """[{"id":"PR99","nom":"P+R Test","commune":"Pau","nb_places":80,"lignes":"F,T1"}]"""
                    url.contains("idecycle") ->
                        """[{"id":"C99","nom":"Station Test","commune":"Pau","capacite":10,"velos_disponibles":3,"places_disponibles":7}]"""
                    url.contains("vehicules") ->
                        """[{"numero_parc":"901","ligne":"F","marque":"Van Hool","modele":"A330","energie":"Hydrogène"}]"""
                    else -> "[]"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody(null))
                    .build()
            }
            .build()

        val service = IdelisExploreService(client)
        val prs = service.fetchParkAndRide().getOrThrow()
        assertEquals(1, prs.size)
        assertEquals("P+R Test", prs.first().name)
        assertEquals(80, prs.first().capacity)

        val bikes = service.fetchIdeCycleStations().getOrThrow()
        assertEquals(1, bikes.size)
        assertEquals(3, bikes.first().availableBikes)

        val fleet = service.fetchFleetVehicles().getOrThrow()
        assertEquals(1, fleet.size)
        assertEquals("901", fleet.first().vehicleId)
        assertEquals(0, fleet.first().speedKmh)
        assertEquals(0, fleet.first().delayMinutes)
    }

    @Test
    fun `siri service no longer exposes simulated delay generator`() {
        val methods = IdelisSiriService::class.java.declaredMethods.map { it.name }
        assertFalse(methods.contains("generateSimulatedSiriVisits"))
    }

    @Test
    fun `github updater validates official asset url and rejects missing sha256 and http downgrade`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()

        assertTrue(
            GitHubUpdaterService.isOfficialReleaseAssetUrl(
                "https://github.com/kanooob/bus/releases/download/v4.2.0/app-release.apk",
                "kanooob",
                "bus",
                ".apk"
            )
        )
        assertFalse(
            GitHubUpdaterService.isOfficialReleaseAssetUrl(
                "https://evil.example.com/kanooob/bus/releases/download/v4.2.0/app.apk",
                "kanooob",
                "bus",
                ".apk"
            )
        )
        assertFalse(
            GitHubUpdaterService.isOfficialReleaseAssetUrl(
                "http://github.com/kanooob/bus/releases/download/v4.2.0/app.apk",
                "kanooob",
                "bus",
                ".apk"
            )
        )

        val sha = "a".repeat(64)
        assertEquals(sha, GitHubUpdaterService.extractSha256FromText("sha256:$sha app.apk", "app.apk"))

        val updater = GitHubUpdaterService(httpClientReturning(302, "", "http://insecure.example.com/a.apk"))
        val badRepoRelease = GitHubReleaseInfo(
            tagName = "v9.9.9",
            versionName = "9.9.9",
            releaseName = "Test",
            releaseNotes = "",
            htmlUrl = "https://github.com/kanooob/bus/releases",
            apkDownloadUrl = "https://evil.example.com/app.apk",
            apkFileName = "app.apk",
            apkSizeBytes = 100L,
            isNewerThanCurrent = true,
            apkSha256 = sha
        )
        assertTrue(updater.downloadApk(context, badRepoRelease) { _, _, _ -> }.isFailure)

        val missingShaRelease = badRepoRelease.copy(
            apkDownloadUrl = "https://github.com/kanooob/bus/releases/download/v9.9.9/app.apk",
            apkSha256 = null
        )
        assertTrue(updater.downloadApk(context, missingShaRelease) { _, _, _ -> }.isFailure)

        val downgradeRelease = missingShaRelease.copy(apkSha256 = sha)
        assertTrue(updater.downloadApk(context, downgradeRelease) { _, _, _ -> }.isFailure)
    }

    @Test
    fun `gtfs download rejects zero stops archive and preserves existing room routes`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, IdelisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            db.routeDao().insertRoutes(
                listOf(GtfsRoute("KEEP_1", "F", "Fébus", "F18700", "121212"))
            )

            val badZip = buildZip(
                mapOf(
                    "stops.txt" to "stop_id,stop_name\n",
                    "routes.txt" to "route_id,route_short_name,route_long_name\nR1,1,Ligne 1\n"
                )
            )
            val client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(badZip.toResponseBody(null))
                        .build()
                }
                .build()

            val service = GtfsDownloadService(db, client)
            val report = service.downloadAndProcessGtfsZip()
            assertFalse(report.success)
            assertNotNull(report.errorMessage)
            // L'ancien cache Room doit rester intact
            assertEquals(1, db.routeDao().getRouteCount())
        } finally {
            db.close()
        }
    }

    @Test
    fun `wayback timestamp formatter returns readable french date`() {
        assertEquals("10/11/2026 10:15", WaybackGtfsFetcher.formatWaybackTimestamp("20261110101500"))
        assertEquals("10/11/2026", WaybackGtfsFetcher.formatWaybackTimestamp("20261110"))
        assertNull(WaybackGtfsFetcher.formatWaybackTimestamp("bad"))
    }

    @Test
    fun `location freshness helper validates bounds age and accuracy`() {
        assertTrue(LocationFreshnessHelper.areCoordinatesValid(43.2951, -0.3708))
        assertFalse(LocationFreshnessHelper.areCoordinatesValid(Double.NaN, -0.3708))
        assertFalse(LocationFreshnessHelper.areCoordinatesValid(Double.POSITIVE_INFINITY, 0.0))
        assertFalse(LocationFreshnessHelper.areCoordinatesValid(95.0, -0.3708))
        assertFalse(LocationFreshnessHelper.areCoordinatesValid(0.0, 0.0))

        val now = 1_000_000_000L
        val fresh = Location("gps").apply {
            latitude = 43.2951
            longitude = -0.3708
            time = now - 60_000L
            accuracy = 25f
        }
        assertTrue(LocationFreshnessHelper.evaluate(fresh, nowWallMs = now, nowElapsedRealtimeNanos = 0L).isUsable)

        val stale = Location("gps").apply {
            latitude = 43.2951
            longitude = -0.3708
            time = now - (6 * 60_000L)
            accuracy = 25f
        }
        assertEquals(
            LocationFreshnessHelper.Issue.STALE,
            LocationFreshnessHelper.evaluate(stale, nowWallMs = now, nowElapsedRealtimeNanos = 0L).issue
        )

        val inaccurate = Location("network").apply {
            latitude = 43.2951
            longitude = -0.3708
            time = now - 10_000L
            accuracy = 450f
        }
        assertEquals(
            LocationFreshnessHelper.Issue.LOW_ACCURACY,
            LocationFreshnessHelper.evaluate(inaccurate, nowWallMs = now, nowElapsedRealtimeNanos = 0L).issue
        )
    }

    @Test
    fun `web scraper rejects invalid coordinates before sending request`() = runTest {
        var calls = 0
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("".toResponseBody(null))
                    .build()
            }
            .build()
        val scraper = IdelisWebScraperService(client = client)
        assertTrue(scraper.autocompleteByLatLng(Double.NaN, -0.37).isFailure)
        assertTrue(scraper.autocompleteByLatLng(120.0, -0.37).isFailure)
        assertEquals(0, calls)
    }

    @Test
    fun `widget rate limit blocks rapid duplicate actions`() {
        IdelisAppWidgetProvider.resetRateLimitForTests()
        assertTrue(IdelisAppWidgetProvider.shouldAllowWidgetAction(IdelisAppWidgetProvider.ACTION_REFRESH_WIDGET, 7, nowElapsedMs = 10_000L))
        assertFalse(IdelisAppWidgetProvider.shouldAllowWidgetAction(IdelisAppWidgetProvider.ACTION_REFRESH_WIDGET, 7, nowElapsedMs = 10_500L))
        assertTrue(IdelisAppWidgetProvider.shouldAllowWidgetAction(IdelisAppWidgetProvider.ACTION_REFRESH_WIDGET, 7, nowElapsedMs = 12_500L))
    }

    @Test
    fun `widget receiver custom actions are not exported via implicit intent resolution`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val refreshMatches = pm.queryBroadcastReceivers(
            Intent(IdelisAppWidgetProvider.ACTION_REFRESH_WIDGET),
            PackageManager.MATCH_DEFAULT_ONLY
        )
        assertTrue(
            refreshMatches.none { it.activityInfo.name == IdelisAppWidgetProvider::class.java.name }
        )
    }
}
