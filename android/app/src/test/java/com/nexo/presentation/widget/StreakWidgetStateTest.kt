package com.nexo.presentation.widget

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

class StreakWidgetStateTest {
    private val noon = LocalTime.of(12, 0)

    @Test
    fun streakWidgetState_goalMetToday_happyWithStreak() {
        val state = streakWidgetState(streakDays = 5, minutesToday = 30, goalMinutes = 30, time = noon)

        assertEquals(StreakWidgetState(MascotMood.HAPPY, StreakMessage.StreakKept(5)), state)
    }

    @Test
    fun streakWidgetState_goalMetLateAtNight_staysHappy() {
        val state = streakWidgetState(streakDays = 3, minutesToday = 45, goalMinutes = 30, time = LocalTime.of(23, 0))

        assertEquals(MascotMood.HAPPY, state.mood)
    }

    @Test
    fun streakWidgetState_notMetMidday_neutralWithMinutesLeft() {
        val state = streakWidgetState(streakDays = 4, minutesToday = 10, goalMinutes = 30, time = noon)

        assertEquals(StreakWidgetState(MascotMood.NEUTRAL, StreakMessage.MinutesLeft(20)), state)
    }

    @Test
    fun streakWidgetState_notMetJustBeforeNine_sleepy() {
        val state = streakWidgetState(streakDays = 4, minutesToday = 0, goalMinutes = 30, time = LocalTime.of(8, 59))

        assertEquals(StreakWidgetState(MascotMood.SLEEPY, StreakMessage.MinutesLeft(30)), state)
    }

    @Test
    fun streakWidgetState_notMetAtNine_neutral() {
        val state = streakWidgetState(streakDays = 4, minutesToday = 0, goalMinutes = 30, time = LocalTime.of(9, 0))

        assertEquals(MascotMood.NEUTRAL, state.mood)
    }

    @Test
    fun streakWidgetState_notMetJustBeforeEightPm_notAtRisk() {
        val state = streakWidgetState(streakDays = 4, minutesToday = 0, goalMinutes = 30, time = LocalTime.of(19, 59))

        assertEquals(StreakWidgetState(MascotMood.NEUTRAL, StreakMessage.MinutesLeft(30)), state)
    }

    @Test
    fun streakWidgetState_notMetAtEightPmWithNoReading_sadAtRisk() {
        val state = streakWidgetState(streakDays = 4, minutesToday = 0, goalMinutes = 30, time = LocalTime.of(20, 0))

        assertEquals(StreakWidgetState(MascotMood.SAD, StreakMessage.AtRisk), state)
    }

    @Test
    fun streakWidgetState_notMetAtNightWithSomeReading_surprisedAtRisk() {
        val state = streakWidgetState(streakDays = 4, minutesToday = 12, goalMinutes = 30, time = LocalTime.of(22, 30))

        assertEquals(StreakWidgetState(MascotMood.SURPRISED, StreakMessage.AtRisk), state)
    }

    @Test
    fun streakWidgetState_noStreakInTheEvening_neutralStartToday() {
        val state = streakWidgetState(streakDays = 0, minutesToday = 5, goalMinutes = 30, time = LocalTime.of(21, 0))

        assertEquals(StreakWidgetState(MascotMood.NEUTRAL, StreakMessage.StartToday), state)
    }

    @Test
    fun streakWidgetState_noGoal_neutralStartToday() {
        val state = streakWidgetState(streakDays = 7, minutesToday = 50, goalMinutes = null, time = noon)

        assertEquals(StreakWidgetState(MascotMood.NEUTRAL, StreakMessage.StartToday), state)
    }

    @Test
    fun streakWidgetState_zeroGoal_neutralStartToday() {
        val state = streakWidgetState(streakDays = 2, minutesToday = 0, goalMinutes = 0, time = noon)

        assertEquals(StreakWidgetState(MascotMood.NEUTRAL, StreakMessage.StartToday), state)
    }

    @Test
    fun nextWidgetRefresh_justAfterMidnight_nextIsNineAm() {
        val now = LocalDateTime.of(2026, 12, 8, 0, 1)

        assertEquals(LocalDateTime.of(2026, 12, 8, 9, 0), nextWidgetRefresh(now))
    }

    @Test
    fun nextWidgetRefresh_midday_nextIsEightPm() {
        val now = LocalDateTime.of(2026, 12, 8, 12, 0)

        assertEquals(LocalDateTime.of(2026, 12, 8, 20, 0), nextWidgetRefresh(now))
    }

    @Test
    fun nextWidgetRefresh_atEightPm_nextIsAfterMidnightTomorrow() {
        val now = LocalDateTime.of(2026, 12, 8, 20, 0)

        assertEquals(LocalDateTime.of(2026, 12, 9, 0, 1), nextWidgetRefresh(now))
    }

    @Test
    fun nextWidgetRefresh_atMidnight_nextIsOneMinuteLater() {
        val now = LocalDateTime.of(2026, 12, 8, 0, 0)

        assertEquals(LocalDateTime.of(2026, 12, 8, 0, 1), nextWidgetRefresh(now))
    }
}
