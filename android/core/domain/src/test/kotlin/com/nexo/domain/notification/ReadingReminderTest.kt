package com.nexo.domain.notification

import com.nexo.domain.streak.ReadingStreak
import com.nexo.domain.streak.StreakStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class ReadingReminderTest {
    private val today = LocalDate.of(2026, 12, 1)

    private fun streak(
        days: Int,
        status: StreakStatus,
        todayMinutes: Int = 0,
        goal: Int = 15,
    ) = ReadingStreak(days = days, status = status, best = days, todayMinutes = todayMinutes, goalMinutes = goal)

    @Test
    fun doneToday_needsNoReminder() {
        assertNull(readingReminderFor(streak(4, StreakStatus.DONE_TODAY, todayMinutes = 20), today))
    }

    @Test
    fun aLiveStreakAtRisk_isNamedWithWhatTodayStillNeeds() {
        val draft = readingReminderFor(streak(5, StreakStatus.AT_RISK, todayMinutes = 6), today)!!

        assertEquals(READING_REMINDER_STREAK_KEY, draft.i18nKey)
        assertEquals(mapOf("p1" to "5", "p2" to "9"), draft.i18nParams)
        assertEquals(Category.NUDGE, draft.category)
        assertEquals(Interruption.SYSTEM, draft.interruption)
    }

    @Test
    fun aOneDayRunOrNone_getsThePlainGoalReminder() {
        val oneDay = readingReminderFor(streak(1, StreakStatus.AT_RISK), today)!!
        val none = readingReminderFor(streak(0, StreakStatus.NONE), today)!!

        assertEquals(READING_REMINDER_DAILY_KEY, oneDay.i18nKey)
        assertEquals(READING_REMINDER_DAILY_KEY, none.i18nKey)
        assertEquals(mapOf("p1" to "15"), none.i18nParams)
    }

    @Test
    fun bothKindsShareOneKeyPerDay_soAtMostOneIsDelivered() {
        val streakKey = readingReminderFor(streak(5, StreakStatus.AT_RISK), today)!!.dedupKey
        val dailyKey = readingReminderFor(streak(0, StreakStatus.NONE), today)!!.dedupKey

        assertEquals(streakKey, dailyKey)
        assertEquals("reading-reminder:2026-12-01", dailyKey)
    }

    @Test
    fun reminderTime_parsesOnlyRealClockTimes() {
        assertEquals(LocalTime.of(20, 0), parseReminderTime("20:00"))
        assertNull(parseReminderTime("24:00"))
        assertNull(parseReminderTime("8"))
        assertNull(parseReminderTime("ab:cd"))
    }

    @Test
    fun nextReminder_isLaterTodayOrTomorrow() {
        val zone = ZoneId.of("America/Bogota")
        val morning = ZonedDateTime.of(2026, 12, 1, 9, 0, 0, 0, zone)
        val night = ZonedDateTime.of(2026, 12, 1, 21, 0, 0, 0, zone)
        val time = LocalTime.of(20, 0)

        assertEquals(Duration.ofHours(11), delayUntilNextReminder(time, morning))
        assertEquals(Duration.ofHours(23), delayUntilNextReminder(time, night))
        assertEquals(Duration.ofDays(1), delayUntilNextReminder(time, morning.with(time)))
    }

    @Test
    fun aRunDelayedPastMidnight_staysQuiet() {
        val time = LocalTime.of(20, 0)
        assertTrue(isReminderWindowOpen(time, LocalTime.of(20, 5)))
        assertFalse(isReminderWindowOpen(time, LocalTime.of(0, 30)))
    }
}
