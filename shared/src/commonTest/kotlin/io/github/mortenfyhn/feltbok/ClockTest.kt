package io.github.mortenfyhn.feltbok

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Dates in Norwegian time around the edges a field trip can cross (#201): local midnight, where
 *  Norway's date differs from UTC's, the year turn, and the daylight saving changes (a 23-hour day
 *  on 29 March 2026 and a 25-hour day on 25 October 2026). */
class ClockTest {
    private val oslo = TimeZone.of("Europe/Oslo")
    private val names = DateNames(
        months = listOf("jan", "feb", "mar", "apr", "mai", "jun", "jul", "aug", "sep", "okt", "nov", "des"),
        weekdays = listOf("Man", "Tir", "Ons", "Tor", "Fre", "Lør", "Søn"),
        today = "I dag",
        yesterday = "I går",
    )

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime(y, mo, d, h, mi).toInstant(oslo).toEpochMilliseconds()

    private fun note(time: Long, endTime: Long? = null) = Note(
        id = time, time = time, endTime = endTime, species = "kjøttmeis", latin = "Parus major", count = 1, age = "",
        activity = "", sex = "", publicComment = "", privateComment = "", locName = "Sted", locFull = "",
        lat = 63.4, lon = 10.4, locId = "352401",
    )

    private fun labels(today: LocalDate, vararg times: Long) =
        groupNotesByDay(times.map { note(it) }, names, oslo, today).map { it.label to it.notes.size }

    @Test
    fun daysTurnAtLocalMidnightAndOverTheYear() {
        // 00:30 on New Year's Day is still 31 December in UTC.
        val groups = labels(LocalDate(2027, 1, 1), at(2027, 1, 1, 0, 30), at(2026, 12, 31, 23, 30), at(2026, 12, 30, 12, 0))
        assertEquals(listOf("I dag" to 1, "I går" to 1, "Ons 30. des 2026" to 1), groups)
    }

    @Test
    fun aDaylightSavingDayIsOneDay() {
        // From just after midnight to just before the next, on the 23-hour and the 25-hour day.
        assertEquals(listOf("I dag" to 2), labels(LocalDate(2026, 3, 29), at(2026, 3, 29, 0, 30), at(2026, 3, 29, 23, 30)))
        assertEquals(listOf("I dag" to 2), labels(LocalDate(2026, 10, 25), at(2026, 10, 25, 0, 30), at(2026, 10, 25, 23, 30)))
    }

    @Test
    fun aRangeOverAClockChangeShowsAndUploadsLocalTimes() {
        // 01:30 to 03:30 on 29 March is one hour: 02:00 to 03:00 doesn't exist.
        val start = at(2026, 3, 29, 1, 30)
        val end = at(2026, 3, 29, 3, 30)
        assertEquals(3_600_000, end - start)
        assertEquals("29. mar 01:30 – 29. mar 03:30", displayTimeRange(start, end, false, names, oslo))
        val body = Json.parseToJsonElement(sightingJson(note(start, end), 3681, listOf(1), zone = oslo)).jsonObject
        val sent = listOf("startDate", "startTime", "endDate", "endTime").map { body.getValue(it).jsonPrimitive.content }
        // The day starts at 23:00 UTC: midnight is still winter time.
        assertEquals(listOf("2026-03-28T23:00:00Z", "01:30", "2026-03-28T23:00:00Z", "03:30"), sent)
    }

    @Test
    fun theFutureStartsAtLocalMidnight() {
        // Two minutes apart, and the same day in UTC, but tomorrow in Norway.
        val now = at(2026, 12, 31, 23, 59)
        assertEquals(UploadProblem.FUTURE, uploadProblem(note(at(2027, 1, 1, 0, 1)), now, oslo))
        assertNull(uploadProblem(note(at(2027, 1, 1, 0, 1)), at(2027, 1, 1, 0, 0), oslo))
    }
}
