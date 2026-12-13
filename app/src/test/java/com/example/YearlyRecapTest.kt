package com.example

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.YearlyRecapManager
import com.example.data.model.AppUpdateCheckFrequency
import com.example.data.model.CurrentYearDetailedStats
import com.example.data.model.DepartureComparison
import com.example.data.model.DepartureStatus
import com.example.data.model.GtfsStop
import com.example.data.model.GtfsSyncFrequency
import com.example.data.model.InAppRefreshFrequency
import com.example.data.model.LineStatEntry
import com.example.data.model.PrimaryColorMode
import com.example.data.model.RankedLineStat
import com.example.data.model.RankedStopStat
import com.example.data.model.StopStatEntry
import com.example.data.model.ThemeMode
import com.example.data.model.TimeSlotSummary
import com.example.data.model.UpdateNetworkMode
import com.example.data.model.WidgetLocationFrequency
import com.example.data.model.WidgetRefreshFrequency
import com.example.data.model.YearComparisonSummary
import com.example.data.model.YearlyRecapIndexItem
import com.example.data.model.YearlyRecapPresentation
import com.example.data.model.YearlyRecapSnapshot
import com.example.ui.components.SettingsModal
import com.example.ui.recap.DecemberRecapBanner
import com.example.ui.recap.RecapShareImageGenerator
import com.example.ui.recap.YearlyRecapStoriesScreen
import com.example.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class YearlyRecapTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun parisCalendar(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Calendar {
        return Calendar.getInstance(TimeZone.getTimeZone("Europe/Paris")).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
    }

    @Test
    fun `yearly recap manager tracks openings, canonical stops, lines, delays, and compacts elapsed years`() {
        val tempFile = File.createTempFile("yearly_recap_test_", ".json")
        tempFile.deleteOnExit()
        tempFile.delete()

        var currentCal = parisCalendar(2025, Calendar.MARCH, 12, hour = 8, minute = 15)
        val manager = YearlyRecapManager(tempFile) { currentCal.clone() as Calendar }

        val bosquetId = GtfsStop(stopId = "ID_BOSQUET", stopName = "Pôle Bosquet", stopDesc = "", parentStation = "Bosquet")
        val bosquetWeb = GtfsStop(stopId = "WEB_Bosquet", stopName = "Bosquet", stopDesc = "", parentStation = "Bosquet")
        val verdun = GtfsStop(stopId = "ID_VERDUN", stopName = "Verdun", stopDesc = "", parentStation = "Verdun")

        // 2025 : ouvertures, arrêts, lignes et retards (+4 min, -2 min, max 4)
        manager.recordAppOpen(bosquetId)
        currentCal = parisCalendar(2025, Calendar.MARCH, 12, hour = 8, minute = 30)
        manager.recordAppOpen(bosquetWeb) // Même arrêt canonique que Pôle Bosquet
        manager.recordStopSelected(verdun)

        val depLate = DepartureComparison(
            id = "d1",
            lineRef = "F",
            lineName = "Fébus",
            destinationName = "Pau Hôpital",
            routeColorHex = "#F7C916",
            routeTextColorHex = "#121212",
            aimedDepartureTimeFormatted = "08:35",
            expectedDepartureTimeFormatted = "08:39",
            delayMinutes = 4,
            status = DepartureStatus.DELAYED,
            isRealTime = true,
            minutesUntilDeparture = 5L,
            comparisonLabel = "+4 min"
        )
        val depEarly = DepartureComparison(
            id = "d2",
            lineRef = "T1",
            lineName = "Ligne T1",
            destinationName = "Pau CSTJF",
            routeColorHex = "#00559B",
            routeTextColorHex = "#FFFFFF",
            aimedDepartureTimeFormatted = "08:40",
            expectedDepartureTimeFormatted = "08:38",
            delayMinutes = -2,
            status = DepartureStatus.EARLY,
            isRealTime = true,
            minutesUntilDeparture = 8L,
            comparisonLabel = "-2 min"
        )

        manager.recordDeparturesObserved(bosquetId, listOf(depLate, depEarly))
        // Rafraîchissement identique : ne doit pas doubler +4 / -2
        manager.recordDeparturesObserved(bosquetId, listOf(depLate, depEarly))
        // Le bus d1 passe de +4 à +6 min -> delta +2 -> cumul 4 + 2 - 2 = 4 min, max = 6 min
        manager.recordDeparturesObserved(bosquetId, listOf(depLate.copy(delayMinutes = 6), depEarly))
        manager.recordLineInteraction(depLate)

        // Ajoute de nombreux compteurs bruts en 2025 pour vérifier que la compaction allège le fichier JSON
        val raw2025 = manager.getDetailedStatsForYear(2025)
        assertNotNull(raw2025)
        assertEquals(2, raw2025!!.openingsCount)
        assertEquals(4, raw2025.cumulativeDelayMinutes)
        assertEquals(6, raw2025.maxDelayMinutes)
        assertEquals(2, raw2025.stopCounts.size) // Bosquet unifié + Verdun

        // Enrichit artificiellement 2025 avec plusieurs arrêts supplémentaires avant bascule d'année
        val bloatedStops = raw2025.stopCounts.toMutableMap()
        for (i in 1..20) {
            val key = "extra_stop_$i"
            bloatedStops[key] = StopStatEntry(stopKey = key, stopId = "S$i", stopName = "Arrêt Extra $i", count = 1)
        }
        manager.seedDetailedStatsForTesting(raw2025.copy(stopCounts = bloatedStops))
        val sizeBeforeCompaction = tempFile.length()

        // Passage en 2026 : ouverture en décembre 2026 -> doit compacter 2025 et supprimer ses compteurs bruts
        currentCal = parisCalendar(2026, Calendar.DECEMBER, 13, hour = 17, minute = 45)
        manager.recordAppOpen(verdun)

        assertNull("Les compteurs bruts de 2025 doivent être supprimés après compaction", manager.getDetailedStatsForYear(2025))
        val compacted2025 = manager.getCompactedSnapshotForYear(2025)
        assertNotNull("Le snapshot compacté de 2025 doit exister", compacted2025)
        assertTrue(compacted2025!!.isCompacted)
        assertEquals(2, compacted2025.totalOpenings)
        assertEquals(3, compacted2025.topStops.size)
        assertEquals("F", compacted2025.favoriteLine?.lineRef)
        assertEquals(4, compacted2025.cumulativeDelayMinutes)
        assertEquals(6, compacted2025.maxDelayMinutes)

        // Vérifie la comparaison 2025 -> 2026 (Slide 5 présente en 2026, absente en 2025)
        val recap2025 = manager.getOrGenerateRecap(2025)
        assertNull("2025 n'a pas d'année précédente", recap2025.comparison)

        val dep2026T2 = DepartureComparison(
            id = "d26",
            lineRef = "T2",
            lineName = "Ligne T2",
            destinationName = "Pau Centre",
            routeColorHex = "#E96320",
            routeTextColorHex = "#FFFFFF",
            aimedDepartureTimeFormatted = "17:50",
            expectedDepartureTimeFormatted = "17:48",
            delayMinutes = -2,
            status = DepartureStatus.EARLY,
            isRealTime = true,
            minutesUntilDeparture = 3L,
            comparisonLabel = "-2 min"
        )
        manager.recordAppOpen(verdun)
        manager.recordAppOpen(verdun)
        manager.recordLineInteraction(dep2026T2)
        manager.recordDeparturesObserved(verdun, listOf(dep2026T2))

        val recap2026 = manager.getOrGenerateRecap(2026)
        assertEquals(3, recap2026.snapshot.totalOpenings)
        assertEquals(-2, recap2026.snapshot.cumulativeDelayMinutes)
        assertNotNull("2026 doit avoir une comparaison avec 2025", recap2026.comparison)
        assertEquals(1, recap2026.comparison!!.openingsDelta)
        assertEquals(50, recap2026.comparison!!.openingsPercentChange)
        assertTrue(recap2026.comparison!!.stopChanged)
        assertTrue(recap2026.comparison!!.lineChanged)

        val availableYears = manager.getAvailableRecapYears().map { it.year }
        assertEquals(listOf(2026, 2025), availableYears)
        assertTrue(sizeBeforeCompaction > 0L)
    }

    @Test
    fun `consultation of elapsed uncompacted year triggers automatic compaction and raw deletion`() {
        val tempFile = File.createTempFile("yearly_recap_consult_", ".json")
        tempFile.deleteOnExit()
        tempFile.delete()

        val currentCal = parisCalendar(2026, Calendar.DECEMBER, 13, hour = 10, minute = 0)
        val manager = YearlyRecapManager(tempFile) { currentCal.clone() as Calendar }

        val seed2024 = CurrentYearDetailedStats(
            year = 2024,
            openingsCount = 12,
            stopCounts = mapOf(
                "bosquet" to StopStatEntry("bosquet", "ID_BOSQUET", "Pôle Bosquet", 10),
                "verdun" to StopStatEntry("verdun", "ID_VERDUN", "Verdun", 4)
            ),
            lineCounts = mapOf(
                "T1" to LineStatEntry("T1", "Ligne T1", "#00559B", "#FFFFFF", null, 7)
            ),
            hourCounts = mapOf(8 to 9, 18 to 3),
            dayOfWeekCounts = mapOf(Calendar.MONDAY to 6),
            maxDelayMinutes = 8,
            cumulativeDelayMinutes = 11,
            delayObservationsCount = 5,
            delayedCount = 3,
            onTimeCount = 1,
            earlyCount = 1
        )
        manager.seedDetailedStatsForTesting(seed2024)
        assertNotNull(manager.getDetailedStatsForYear(2024))

        val presentation = manager.getOrGenerateRecap(2024)
        assertTrue(presentation.snapshot.isCompacted)
        assertEquals(12, presentation.snapshot.totalOpenings)
        assertEquals("T1", presentation.snapshot.favoriteLine?.lineRef)
        assertNull("Les données brutes de 2024 doivent être supprimées à la consultation", manager.getDetailedStatsForYear(2024))
        assertNotNull(manager.getCompactedSnapshotForYear(2024))
    }

    @Test
    fun `share image generator renders 1080x1440 poster bitmap`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val presentation = samplePresentation(withComparison = true)
        val bitmap = RecapShareImageGenerator.renderPosterBitmap(context, presentation, lineIconBitmap = null)
        assertEquals(1080, bitmap.width)
        assertEquals(1440, bitmap.height)
        bitmap.recycle()
    }

    @Test
    fun `stories screen shows 5 slides without previous year and 6 slides with comparison plus tap navigation`() {
        var dismissCount = 0
        val presentationWithComparison = samplePresentation(withComparison = true)

        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                YearlyRecapStoriesScreen(
                    presentation = presentationWithComparison,
                    onDismiss = { dismissCount++ }
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("yearly_recap_stories_screen").assertIsDisplayed()
        composeTestRule.onNodeWithText("100 % local", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("1 / 6").assertIsDisplayed()

        // Tap côté droit pour avancer à travers les 6 slides
        val stage = composeTestRule.onNodeWithTag("recap_story_stage")
        stage.performTouchInput { click(Offset(width * 0.85f, height * 0.5f)) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("2 / 6").assertIsDisplayed()

        stage.performTouchInput { click(Offset(width * 0.85f, height * 0.5f)) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("3 / 6").assertIsDisplayed()

        stage.performTouchInput { click(Offset(width * 0.85f, height * 0.5f)) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("4 / 6").assertIsDisplayed()

        stage.performTouchInput { click(Offset(width * 0.85f, height * 0.5f)) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("5 / 6").assertIsDisplayed()

        stage.performTouchInput { click(Offset(width * 0.85f, height * 0.5f)) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("6 / 6").assertIsDisplayed()
        composeTestRule.onNodeWithTag("recap_share_image_button")
            .performScrollTo()
            .assertIsDisplayed()

        // Tap côté gauche pour revenir à la slide précédente (Slide 5)
        stage.performTouchInput { click(Offset(width * 0.15f, height * 0.5f)) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("5 / 6").assertIsDisplayed()

        // Fermeture via bouton dédié
        composeTestRule.onNodeWithTag("recap_close_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, dismissCount)
    }

    @Test
    fun `stories screen hides slide 5 when no previous year data exists`() {
        val presentationWithoutComparison = samplePresentation(withComparison = false)

        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = true) {
                YearlyRecapStoriesScreen(
                    presentation = presentationWithoutComparison,
                    onDismiss = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("1 / 5").assertIsDisplayed()
    }

    @Test
    fun `settings modal shows Mes Recaps section and opens selected year and december banner triggers callbacks`() {
        var openedYear: Int? = null
        var bannerOpened = false
        var bannerDismissed = false

        val years = listOf(
            YearlyRecapIndexItem(
                year = 2026,
                totalOpenings = 42,
                favoriteStopName = "Pôle Bosquet",
                favoriteLine = RankedLineStat("F", "Fébus", "#F7C916", "#121212", null, 30),
                cumulativeDelayMinutes = 14,
                maxDelayMinutes = 5,
                isCompacted = false,
                isCurrentYear = true
            ),
            YearlyRecapIndexItem(
                year = 2025,
                totalOpenings = 30,
                favoriteStopName = "Verdun",
                favoriteLine = RankedLineStat("T1", "Ligne T1", "#00559B", "#FFFFFF", null, 20),
                cumulativeDelayMinutes = -3,
                maxDelayMinutes = 4,
                isCompacted = true,
                isCurrentYear = false
            )
        )

        composeTestRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                androidx.compose.foundation.layout.Column {
                    DecemberRecapBanner(
                        year = 2026,
                        openingsCount = 42,
                        favoriteLine = years.first().favoriteLine,
                        isDarkTheme = false,
                        onOpenRecap = { bannerOpened = true },
                        onDismiss = { bannerDismissed = true }
                    )
                    SettingsModal(
                        isDarkTheme = false,
                        themeMode = ThemeMode.SYSTEM,
                        onSelectThemeMode = {},
                        primaryColorMode = PrimaryColorMode.APP_DEFAULT,
                        onSelectPrimaryColorMode = {},
                        inAppRefreshFrequency = InAppRefreshFrequency.EVERY_1_MIN,
                        onSelectInAppRefreshFrequency = {},
                        widgetRefreshFrequency = WidgetRefreshFrequency.EVERY_15_MIN,
                        onSelectWidgetRefreshFrequency = {},
                        widgetLocationFrequency = WidgetLocationFrequency.EVERY_15_MIN,
                        onSelectWidgetLocationFrequency = {},
                        gtfsSyncFrequency = GtfsSyncFrequency.DAILY_ON_OPEN,
                        onSelectGtfsSyncFrequency = {},
                        appUpdateCheckFrequency = AppUpdateCheckFrequency.DAILY_ON_OPEN,
                        onSelectAppUpdateCheckFrequency = {},
                        updateNetworkMode = UpdateNetworkMode.WIFI_AND_CELLULAR,
                        onSelectUpdateNetworkMode = {},
                        availableRecapYears = years,
                        onOpenYearlyRecap = { year -> openedYear = year },
                        onDismissRequest = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("december_recap_card").assertIsDisplayed().performClick()
        assertTrue(bannerOpened)
        composeTestRule.onNodeWithTag("december_recap_dismiss_button").performClick()
        assertTrue(bannerDismissed)

        composeTestRule.onNodeWithTag("settings_categories_menu")
            .performScrollToNode(hasTestTag("settings_category_my_recaps"))
        composeTestRule.onNodeWithTag("settings_category_my_recaps").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("recap_year_item_2026").assertIsDisplayed()
        composeTestRule.onNodeWithTag("recap_year_item_2025").assertIsDisplayed().performClick()
        assertEquals(2025, openedYear)
    }

    @Test
    fun `december recap banner disappears permanently after opening once while staying available in settings`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = com.example.data.local.PreferencesManager(context)
        prefs.setWelcomeCompleted(true)

        val tempStatsFile = File.createTempFile("yearly_recap_vm_", ".json")
        tempStatsFile.deleteOnExit()
        tempStatsFile.delete()
        val december2026Cal = parisCalendar(2026, Calendar.DECEMBER, 13, hour = 14, minute = 0)
        val recapManager = YearlyRecapManager(tempStatsFile) { december2026Cal.clone() as Calendar }

        val offlineClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.create(null, ""))
                    .build()
            }
            .build()
        val db = com.example.data.local.IdelisDatabase.getInstance(context)
        val repo = com.example.data.repository.IdelisRepository(
            database = db,
            appContext = context,
            preferencesManager = prefs,
            exploreService = com.example.data.remote.IdelisExploreService(offlineClient),
            gtfsDownloadService = com.example.data.remote.GtfsDownloadService(db, offlineClient),
            webScraperService = com.example.data.remote.IdelisWebScraperService(client = offlineClient)
        )

        val shadowMainLooper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun pumpUntil(predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 3000L
            while (!predicate() && System.currentTimeMillis() < deadline) {
                shadowMainLooper.idleFor(java.time.Duration.ofMillis(25))
                Thread.sleep(15)
            }
            shadowMainLooper.idle()
        }

        val vm1 = com.example.ui.viewmodel.TransitBoardViewModel(repo, prefs, recapManager)
        try {
            pumpUntil { vm1.uiState.value.isDecemberRecapBannerVisible }
            assertTrue("La carte de décembre doit être visible avant la première ouverture", vm1.uiState.value.isDecemberRecapBannerVisible)

            // Ouvre le récap une première fois
            vm1.openYearlyRecap(2026)
            pumpUntil { vm1.uiState.value.activeRecapPresentation != null }

            assertFalse("La carte d'accès rapide sur l'accueil doit être masquée après ouverture", vm1.uiState.value.isDecemberRecapBannerVisible)
            assertTrue("L'année 2026 doit rester disponible dans Paramètres > Mes Récaps", vm1.uiState.value.availableRecapYears.any { it.year == 2026 })

            vm1.closeYearlyRecap()
            assertFalse("La carte reste masquée après fermeture des Stories", vm1.uiState.value.isDecemberRecapBannerVisible)
            assertTrue("L'année 2026 reste visible dans Paramètres > Mes Récaps", vm1.uiState.value.availableRecapYears.any { it.year == 2026 })
        } finally {
            vm1.onClearedForTesting()
        }

        // Nouvelle instance (réouverture de l'app) : la carte d'accueil reste masquée, Paramètres conserve 2026
        val vm2 = com.example.ui.viewmodel.TransitBoardViewModel(repo, prefs, recapManager)
        try {
            pumpUntil { vm2.uiState.value.availableRecapYears.any { it.year == 2026 } }
            assertFalse("La carte d'accueil ne doit pas réapparaître au redémarrage après ouverture", vm2.uiState.value.isDecemberRecapBannerVisible)
            assertTrue("Mes Récaps dans Paramètres conserve 2026 au redémarrage", vm2.uiState.value.availableRecapYears.any { it.year == 2026 })
            assertFalse("L'année suivante (2027) reste indépendante", prefs.isDecemberRecapBannerHiddenForYear(2027))
        } finally {
            vm2.onClearedForTesting()
        }
    }

    @Test
    fun `backup export and import preserves yearly recap detailed stats compacted snapshots and hidden december state`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("idelis_user_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = com.example.data.local.PreferencesManager(context)
        prefs.setWelcomeCompleted(true)
        prefs.saveFavoriteStopIds(setOf("ID_BOSQUET"))

        val sourceFile = File.createTempFile("yearly_recap_backup_src_", ".json").apply {
            deleteOnExit()
            delete()
        }
        val dec2026Cal = parisCalendar(2026, Calendar.DECEMBER, 13, hour = 16, minute = 10)
        val sourceManager = YearlyRecapManager(sourceFile) { dec2026Cal.clone() as Calendar }

        // Seed 2025 raw -> auto-compacted when 2026 activity runs
        sourceManager.seedDetailedStatsForTesting(
            CurrentYearDetailedStats(
                year = 2025,
                openingsCount = 19,
                stopCounts = mapOf("verdun" to StopStatEntry("verdun", "ID_VERDUN", "Verdun", 15)),
                lineCounts = mapOf("T1" to LineStatEntry("T1", "Ligne T1", "#00559B", "#FFFFFF", null, 12)),
                hourCounts = mapOf(9 to 10),
                dayOfWeekCounts = mapOf(Calendar.TUESDAY to 8),
                maxDelayMinutes = 6,
                cumulativeDelayMinutes = 9,
                delayObservationsCount = 4,
                delayedCount = 3,
                onTimeCount = 1,
                earlyCount = 0
            )
        )
        val bosquet = GtfsStop(stopId = "ID_BOSQUET", stopName = "Pôle Bosquet", stopDesc = "", parentStation = "Bosquet")
        sourceManager.recordAppOpen(bosquet)
        sourceManager.recordAppOpen(bosquet)
        sourceManager.recordStopSelected(bosquet)
        prefs.markDecemberRecapBannerHiddenForYear(2026)

        val offlineClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.create(null, ""))
                    .build()
            }
            .build()
        val db = com.example.data.local.IdelisDatabase.getInstance(context)
        val repo = com.example.data.repository.IdelisRepository(
            database = db,
            appContext = context,
            preferencesManager = prefs,
            exploreService = com.example.data.remote.IdelisExploreService(offlineClient),
            gtfsDownloadService = com.example.data.remote.GtfsDownloadService(db, offlineClient),
            webScraperService = com.example.data.remote.IdelisWebScraperService(client = offlineClient)
        )

        val shadowMainLooper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun pumpUntil(predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 3000L
            while (!predicate() && System.currentTimeMillis() < deadline) {
                shadowMainLooper.idleFor(java.time.Duration.ofMillis(25))
                Thread.sleep(15)
            }
            shadowMainLooper.idle()
        }

        val vmExport = com.example.ui.viewmodel.TransitBoardViewModel(repo, prefs, sourceManager)
        val exportedJson = try {
            pumpUntil { vmExport.uiState.value.availableRecapYears.any { it.year == 2026 } }
            vmExport.exportBackupJson()
        } finally {
            vmExport.onClearedForTesting()
        }

        assertTrue("Le JSON de sauvegarde doit contenir yearlyRecap", exportedJson.contains("\"yearlyRecap\""))

        // Efface les préférences et crée un stockage vierge pour simuler une restauration sur nouvel appareil
        context.getSharedPreferences("idelis_user_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        prefs.setWelcomeCompleted(true)
        val targetFile = File.createTempFile("yearly_recap_backup_dst_", ".json").apply {
            deleteOnExit()
            delete()
        }
        val targetManager = YearlyRecapManager(targetFile) { dec2026Cal.clone() as Calendar }

        val vmImport = com.example.ui.viewmodel.TransitBoardViewModel(repo, prefs, targetManager)
        try {
            vmImport.importBackupJson(exportedJson)
            pumpUntil {
                vmImport.uiState.value.availableRecapYears.any { it.year == 2025 } &&
                    vmImport.uiState.value.backupRestoreMessage != null
            }

            assertTrue(prefs.isDecemberRecapBannerHiddenForYear(2026))
            assertFalse(vmImport.uiState.value.isDecemberRecapBannerVisible)
            assertTrue(
                vmImport.uiState.value.backupRestoreMessage?.contains("récaps") == true
            )

            val restored2025 = targetManager.getOrGenerateRecap(2025)
            assertEquals(19, restored2025.snapshot.totalOpenings)
            assertEquals("T1", restored2025.snapshot.favoriteLine?.lineRef)
            assertTrue(restored2025.snapshot.isCompacted)

            val restored2026 = targetManager.getOrGenerateRecap(2026)
            assertTrue(restored2026.snapshot.totalOpenings >= 2)
            assertEquals("Pôle Bosquet", restored2026.snapshot.topStops.firstOrNull()?.stopName)
            assertNotNull("La comparaison 2025->2026 doit être préservée après restauration", restored2026.comparison)
        } finally {
            vmImport.onClearedForTesting()
        }
    }

    private fun samplePresentation(withComparison: Boolean): YearlyRecapPresentation {
        val favStop = RankedStopStat("ID_BOSQUET", "Pôle Bosquet", 42)
        val favLine = RankedLineStat("F", "Fébus", "#F7C916", "#121212", null, 55)
        val snapshot = YearlyRecapSnapshot(
            year = 2026,
            totalOpenings = 84,
            favoriteTimeSlot = TimeSlotSummary(
                label = "Matin (08h – 09h)",
                shortLabel = "08h – 09h",
                peakHour = 8,
                peakHourCount = 21,
                peakDayLabel = "Mardi"
            ),
            topStops = listOf(
                favStop,
                RankedStopStat("ID_VERDUN", "Verdun", 24),
                RankedStopStat("ID_GARE", "Gare de Pau", 12)
            ),
            favoriteLine = favLine,
            topLines = listOf(favLine),
            maxDelayMinutes = 7,
            cumulativeDelayMinutes = 19,
            delayObservationsCount = 30,
            delayedCount = 14,
            onTimeCount = 10,
            earlyCount = 6,
            hourlyDistribution = List(24) { h -> if (h == 8) 21 else 2 },
            isCompacted = false
        )
        val comparison = if (withComparison) {
            YearComparisonSummary(
                previousYear = 2025,
                currentYear = 2026,
                previousOpenings = 60,
                currentOpenings = 84,
                openingsDelta = 24,
                openingsPercentChange = 40,
                previousFavoriteStop = RankedStopStat("ID_VERDUN", "Verdun", 28),
                currentFavoriteStop = favStop,
                stopChanged = true,
                previousFavoriteLine = RankedLineStat("T1", "Ligne T1", "#00559B", "#FFFFFF", null, 33),
                currentFavoriteLine = favLine,
                lineChanged = true,
                previousCumulativeDelayMinutes = 25,
                currentCumulativeDelayMinutes = 19
            )
        } else {
            null
        }
        return YearlyRecapPresentation(
            snapshot = snapshot,
            comparison = comparison,
            isCurrentYear = true
        )
    }
}
