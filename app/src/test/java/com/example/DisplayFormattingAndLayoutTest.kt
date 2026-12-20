package com.example

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.data.model.DepartureComparison
import com.example.data.model.DepartureStatus
import com.example.data.repository.IdelisRepository
import com.example.ui.components.IdelisDepartureRow
import com.example.ui.components.IdelisDisplayFormatter
import com.example.ui.components.IdelisSketchTopBar
import com.example.ui.screens.WelcomeScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.WelcomeDownloadState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DisplayFormattingAndLayoutTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `formatDestinationParts fixes accents punctuation casing and splits quai`() {
        val hameau = IdelisDisplayFormatter.formatDestinationParts("PAU Stades du Hameau (Quai D)")
        assertEquals("Pau Stades du Hameau", hameau.destination)
        assertEquals("Quai D", hameau.quai)

        val hopital = IdelisDisplayFormatter.formatDestinationParts("PAU Hopital F.Mitterrand (Quai B)")
        assertEquals("Pau Hôpital F. Mitterrand", hopital.destination)
        assertEquals("Quai B", hopital.quai)

        val cite = IdelisDisplayFormatter.formatDestinationParts("PAU Cite Multimedia")
        assertEquals("Pau Cité Multimédia", cite.destination)
        assertNull(cite.quai)

        val mazeres = IdelisDisplayFormatter.formatDestinationParts("MAZERES-LEZONS L'Arriou (Quai C)")
        assertEquals("Mazères-Lezons L'Arriou", mazeres.destination)
        assertEquals("Quai C", mazeres.quai)
    }

    @Test
    fun `resolveLineIconUrl always returns official Coxi icon url`() {
        val expectedUrl =
            "https://data.idelis.fr/api/explore/v2.1/catalog/datasets/liste-des-icones-des-lignes/files/d674800139c0f31475e198c21d359975"
        assertEquals(expectedUrl, IdelisRepository.resolveLineIconUrl("COXI", emptyMap()))
        assertEquals(expectedUrl, IdelisRepository.resolveLineIconUrl("Coxitis", emptyMap()))
        assertEquals(expectedUrl, IdelisRepository.resolveLineIconUrl("Ligne COXI", emptyMap()))
        assertEquals(IdelisRepository.COXI_OFFICIAL_ICON_URL, IdelisRepository.resolveLineIconUrl("COX"))
    }

    @Test
    fun `resolveDepartureTiming harmonizes casing and computes delay fallback accurately`() {
        val dep = DepartureComparison(
            id = "t_1",
            lineRef = "F",
            lineName = "Fébus",
            destinationName = "PAU Hopital F.Mitterrand (Quai B)",
            routeColorHex = "FFC107",
            routeTextColorHex = "111111",
            aimedDepartureTimeFormatted = "14:20",
            expectedDepartureTimeFormatted = "14:23",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            minutesUntilDeparture = 0L,
            comparisonLabel = "",
            hasRealGtfsMatch = true,
            isDelayIndeterminate = false
        )
        val timing = IdelisDisplayFormatter.resolveDepartureTiming(dep)
        assertEquals("Imminent", timing.waitTimeText)
        assertEquals("Arrivée 14:23", timing.arrivalLabelText)
        assertEquals("+3min", timing.punctualityText)
        assertEquals(3, timing.effectiveDelayMinutes)
    }

    @Test
    fun `IdelisDepartureRow keeps uniform card height and single-line quai without isolated wrapping`() {
        val shortRow = DepartureComparison(
            id = "short",
            lineRef = "F",
            lineName = "Fébus",
            destinationName = "PAU Cite Multimedia",
            routeColorHex = "FFC107",
            routeTextColorHex = "111111",
            aimedDepartureTimeFormatted = "14:20",
            expectedDepartureTimeFormatted = "14:20",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            minutesUntilDeparture = 0L,
            comparisonLabel = ""
        )
        val longQuaiRow = DepartureComparison(
            id = "long",
            lineRef = "T2",
            lineName = "Ligne T2",
            destinationName = "PAU Stades du Hameau (Quai D)",
            routeColorHex = "E64A19",
            routeTextColorHex = "FFFFFF",
            aimedDepartureTimeFormatted = "14:22",
            expectedDepartureTimeFormatted = "14:22",
            delayMinutes = 0,
            status = DepartureStatus.ON_TIME,
            isRealTime = true,
            minutesUntilDeparture = 2L,
            comparisonLabel = ""
        )

        composeTestRule.setContent {
            MyApplicationTheme {
                Column(modifier = androidx.compose.ui.Modifier.width(360.dp)) {
                    IdelisDepartureRow(departure = shortRow, onClick = {})
                    IdelisDepartureRow(departure = longQuaiRow, onClick = {})
                }
            }
        }

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Fébus").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ligne T2 • Quai D").assertIsDisplayed()
        composeTestRule.onNodeWithText("Pau Cité Multimédia").assertIsDisplayed()
        composeTestRule.onNodeWithText("Pau Stades du Hameau").assertIsDisplayed()
        composeTestRule.onNodeWithText("Imminent").assertIsDisplayed()
        composeTestRule.onNodeWithText("Dans 2min").assertIsDisplayed()

        val shortBounds = composeTestRule.onNodeWithTag("departure_row_short").getUnclippedBoundsInRoot()
        val longBounds = composeTestRule.onNodeWithTag("departure_row_long").getUnclippedBoundsInRoot()
        val heightDiff = kotlin.math.abs((shortBounds.bottom - shortBounds.top).value - (longBounds.bottom - longBounds.top).value)
        assertTrue("Expected equal row heights, diff=$heightDiff", heightDiff < 1.5f)
    }

    @Test
    fun `IdelisSketchTopBar renders formatted stop name and comfortable header buttons`() {
        composeTestRule.setContent {
            MyApplicationTheme {
                IdelisSketchTopBar(
                    stopName = "POLE BOSQUET",
                    onStopClick = {},
                    onTrafficInfoClick = {},
                    onSettingsClick = {},
                    trafficAlertCount = 2
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Pôle Bosquet").assertIsDisplayed()
        composeTestRule.onNodeWithText("Info").assertIsDisplayed()
        composeTestRule.onNodeWithText("Paramètres").assertIsDisplayed()

        val infoBounds = composeTestRule.onNodeWithTag("traffic_info_button").getUnclippedBoundsInRoot()
        val settingsBounds = composeTestRule.onNodeWithTag("settings_button").getUnclippedBoundsInRoot()
        assertTrue((infoBounds.right - infoBounds.left).value >= 48f)
        assertTrue((infoBounds.bottom - infoBounds.top).value >= 48f)
        assertTrue((settingsBounds.right - settingsBounds.left).value >= 48f)
        assertTrue((settingsBounds.bottom - settingsBounds.top).value >= 48f)
    }

    @Test
    fun `WelcomeScreen displays notification card and requests permission on first launch`() {
        var permissionAskedCount = 0
        composeTestRule.setContent {
            MyApplicationTheme {
                WelcomeScreen(
                    welcomeState = WelcomeDownloadState(
                        isRunning = true,
                        isCompleted = false,
                        progress = 0.5f,
                        currentStepText = "Téléchargement..."
                    ),
                    onContinue = {},
                    onSkip = {},
                    onRetry = {},
                    hasAskedNotificationPermission = false,
                    onNotificationPermissionAsked = { permissionAskedCount++ }
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("welcome_notifications_card")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("welcome_notifications_allow_button")
            .performScrollTo()
            .assertIsDisplayed()
        assertTrue("Expected welcome screen to request notification permission automatically", permissionAskedCount >= 1)
    }
}
