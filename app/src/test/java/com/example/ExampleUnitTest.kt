package com.example

import com.example.data.remote.GtfsScheduleIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExampleUnitTest {
    @Test
    fun addition_isCorrect() {
        assertEquals(4, 2 + 2)
    }

    @Test
    fun gtfsTimeHelpers_parseAndFormatIncludingPostMidnight() {
        assertEquals(615, GtfsScheduleIndex.parseTimeToMinutesOfDay("10:15:00"))
        assertEquals(1485, GtfsScheduleIndex.parseTimeToMinutesOfDay("24:45:00"))
        assertNull(GtfsScheduleIndex.parseTimeToMinutesOfDay("invalid"))

        assertEquals("10:18", GtfsScheduleIndex.formatMinutesOfDay(618))
        assertEquals("00:45", GtfsScheduleIndex.formatMinutesOfDay(1485))
        assertEquals("23:55", GtfsScheduleIndex.formatMinutesOfDay(-5))
    }
}
