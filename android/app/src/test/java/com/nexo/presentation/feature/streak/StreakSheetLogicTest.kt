package com.nexo.presentation.feature.streak

import com.nexo.domain.streak.StreakStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StreakSheetLogicTest {
    private val today = LocalDate.of(2026, 12, 19)

    @Test
    fun `ring fraction is the share of the goal`() {
        assertEquals(0.5f, ringFraction(todayMinutes = 10, goalMinutes = 20), 0.0001f)
    }

    @Test
    fun `ring fraction is clamped to full`() {
        assertEquals(1f, ringFraction(todayMinutes = 45, goalMinutes = 20), 0f)
    }

    @Test
    fun `ring fraction is empty before reading`() {
        assertEquals(0f, ringFraction(todayMinutes = 0, goalMinutes = 20), 0f)
    }

    @Test
    fun `ring with no goal is full only after reading`() {
        assertEquals(0f, ringFraction(todayMinutes = 0, goalMinutes = 0), 0f)
        assertEquals(1f, ringFraction(todayMinutes = 3, goalMinutes = 0), 0f)
    }

    @Test
    fun `consecutive met days are joined`() {
        val days = listOf(false, true, true, true, false, true, true)
        assertEquals(listOf(false, true, true, false, false, true, false), connectsToNext(days))
    }

    @Test
    fun `missed days and a lone day are not joined`() {
        assertEquals(List(7) { false }, connectsToNext(List(7) { false }))
        assertEquals(List(7) { false }, connectsToNext(listOf(false, true, false, true, false, true, false)))
    }

    @Test
    fun `celebrates the first done today of the day`() {
        assertTrue(shouldCelebrate(StreakStatus.DONE_TODAY, lastCelebratedDay = null, today = today))
        assertTrue(shouldCelebrate(StreakStatus.DONE_TODAY, lastCelebratedDay = "2026-12-18", today = today))
    }

    @Test
    fun `does not celebrate twice on the same day`() {
        assertFalse(shouldCelebrate(StreakStatus.DONE_TODAY, lastCelebratedDay = "2026-12-19", today = today))
    }

    @Test
    fun `does not celebrate before the goal is met`() {
        assertFalse(shouldCelebrate(StreakStatus.AT_RISK, lastCelebratedDay = null, today = today))
        assertFalse(shouldCelebrate(StreakStatus.NONE, lastCelebratedDay = null, today = today))
    }

    @Test
    fun `celebration starts once when it becomes eligible`() {
        assertFalse(shouldStartCelebration(eligible = false, alreadyStarted = false))
        assertTrue(shouldStartCelebration(eligible = true, alreadyStarted = false))
    }

    @Test
    fun `celebration never restarts or stops being latched`() {
        assertFalse(shouldStartCelebration(eligible = true, alreadyStarted = true))
        assertFalse(shouldStartCelebration(eligible = false, alreadyStarted = true))
    }

    @Test
    fun `goal is shown in progress only when there is one`() {
        assertFalse(showsGoalInProgress(0))
        assertFalse(showsGoalInProgress(-1))
        assertTrue(showsGoalInProgress(20))
    }
}
