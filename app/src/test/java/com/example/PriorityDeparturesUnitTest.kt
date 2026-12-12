package com.example

import com.example.data.model.DepartureComparison
import com.example.data.model.DepartureStatus
import com.example.ui.screens.selectImportantDepartures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PriorityDeparturesUnitTest {

    private fun dep(id: String, line: String, dir: String, min: Long) = DepartureComparison(
        id = id,
        lineRef = line,
        lineName = "Ligne $line",
        destinationName = dir,
        routeColorHex = "FFC107",
        routeTextColorHex = "111111",
        aimedDepartureTimeFormatted = "12:0$min",
        expectedDepartureTimeFormatted = "12:0$min",
        delayMinutes = 0,
        status = DepartureStatus.ON_TIME,
        isRealTime = true,
        minutesUntilDeparture = min,
        comparisonLabel = "À l'heure"
    )

    @Test
    fun selectImportantDepartures_keepsAllWhenSmallList() {
        val small = listOf(
            dep("1", "F", "Gare de Pau", 2),
            dep("2", "F", "Gare de Pau", 12),
            dep("3", "T1", "Université", 5)
        )
        assertEquals(small, selectImportantDepartures(small))
    }

    @Test
    fun selectImportantDepartures_keepsSoonestPerLineAndDirectionInChronologicalOrder() {
        val busyStop = listOf(
            dep("f_gare_1", "F", "PAU Gare de Pau", 2),
            dep("t1_univ_1", "T1", "Université", 4),
            dep("f_gare_2", "F", "Gare de Pau Quai A", 12),
            dep("t2_jurancon_1", "T2", "Jurançon", 14),
            dep("f_hopital_1", "F", "Hôpital", 15),
            dep("t1_univ_2", "T1", "Université", 19),
            dep("t3_lescar_1", "T3", "Lescar", 22),
            dep("f_gare_3", "F", "Gare de Pau", 25),
            dep("t4_lalanne_1", "T4", "Lalanne", 28)
        )

        val essential = selectImportantDepartures(busyStop)
        assertEquals(6, essential.size)
        assertEquals(
            listOf("f_gare_1", "t1_univ_1", "t2_jurancon_1", "f_hopital_1", "t3_lescar_1", "t4_lalanne_1"),
            essential.map { it.id }
        )
        assertFalse(essential.any { it.id == "f_gare_2" || it.id == "f_gare_3" || it.id == "t1_univ_2" })
    }

    @Test
    fun selectImportantDepartures_fillsUpToMinimumSixWhenFewerDistinctDirections() {
        val singleLineBusy = listOf(
            dep("f_1", "F", "Gare de Pau", 2),
            dep("f_2", "F", "Gare de Pau", 10),
            dep("t1_1", "T1", "Université", 14),
            dep("f_3", "F", "Gare de Pau", 20),
            dep("t1_2", "T1", "Université", 24),
            dep("f_4", "F", "Gare de Pau", 30),
            dep("f_5", "F", "Gare de Pau", 40),
            dep("t1_3", "T1", "Université", 44)
        )

        val essential = selectImportantDepartures(singleLineBusy)
        assertTrue(essential.size == 6)
        assertEquals(listOf("f_1", "f_2", "t1_1", "f_3", "t1_2", "f_4"), essential.map { it.id })
    }
}
