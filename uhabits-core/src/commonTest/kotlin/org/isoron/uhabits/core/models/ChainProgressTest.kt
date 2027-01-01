package org.isoron.uhabits.core.models

import org.isoron.platform.time.LocalDate
import org.isoron.platform.time.getToday
import org.isoron.uhabits.core.BaseUnitTest
import org.isoron.uhabits.core.commands.CreateRepetitionCommand
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChainProgressTest : BaseUnitTest() {
    private val chain = Chain(uuid = "c1", name = "Morning")

    private fun step(
        position: Int,
        type: HabitType = HabitType.YES_NO,
        frequency: Frequency = Frequency.DAILY,
        target: Double = 0.0,
        entries: Map<LocalDate, Int> = emptyMap()
    ): Habit {
        val habit = modelFactory.buildHabit()
        habit.name = "step $position"
        habit.type = type
        habit.frequency = frequency
        habit.targetValue = target
        habit.chain = "c1"
        habit.chainPosition = position
        habitList.add(habit)
        for ((date, value) in entries) habit.originalEntries.add(Entry(date, value))
        habit.recompute()
        return habit
    }

    @Test
    fun testStepsAreOrderedAndSkipArchivedHabits() {
        val second = step(1)
        val first = step(0)
        step(2).isArchived = true
        assertEquals(listOf(first, second), chain.steps(habitList))
    }

    @Test
    fun testStateOfEachKindOfStep() {
        val today = getToday()
        assertEquals(StepState.PENDING, step(0).stepState(today))
        assertEquals(StepState.DONE, step(1, entries = mapOf(today to Entry.YES_MANUAL)).stepState(today))
        assertEquals(StepState.SKIPPED, step(2, entries = mapOf(today to Entry.SKIP)).stepState(today))
        assertEquals(StepState.PENDING, step(3, entries = mapOf(today to Entry.NO)).stepState(today))
        val weekly = step(4, frequency = Frequency.WEEKLY, entries = mapOf(today.minus(1) to Entry.YES_MANUAL))
        assertEquals(StepState.NOT_DUE, weekly.stepState(today))
        val water = step(5, type = HabitType.NUMERICAL, target = 8.0, entries = mapOf(today to 2000))
        assertEquals(StepState.PENDING, water.stepState(today))
        val wake = step(6, type = HabitType.TIME_OF_DAY, target = 60.0, entries = mapOf(today to TimeOfDay.encode(90)))
        assertEquals(StepState.DONE, wake.stepState(today))
    }

    @Test
    fun testPastDaysOnlyCountStepsThatHadEntriesByThen() {
        val today = getToday()
        val old = step(0, entries = mapOf(today.minus(2) to Entry.YES_MANUAL))
        val new = step(1, entries = mapOf(today to Entry.YES_MANUAL))
        val steps = listOf(old, new)

        assertEquals(ChainDay(1, 2), chainDay(steps, today, today))
        assertEquals(ChainDay(1, 1), chainDay(steps, today.minus(2), today))
        assertEquals(null, chainDay(steps, today.minus(3), today))
    }

    private fun log(habit: Habit, date: LocalDate, value: Int, notes: String = "", doneAt: Int? = null) {
        CreateRepetitionCommand(habitList, habit, date, value, notes, doneAt).run()
    }

    @Test
    fun testTimeIsKeptWhenAStepIsCheckedTheSameDay() {
        val today = getToday()
        val meal = step(0)
        log(meal, today, Entry.YES_MANUAL)
        assertTrue(meal.doneTime(today) != null)

        log(meal, today, Entry.YES_MANUAL, doneAt = 540)
        log(meal, today, Entry.YES_MANUAL, notes = "eggs")
        assertEquals(540, meal.doneTime(today))

        log(meal, today.minus(1), Entry.YES_MANUAL)
        assertEquals(null, meal.doneTime(today.minus(1)))

        log(meal, today, Entry.SKIP)
        assertEquals(null, meal.doneTime(today))
    }

    @Test
    fun testHabitsOutsideChainsGetNoTime() {
        val habit = step(0)
        habit.chain = ""
        log(habit, getToday(), Entry.YES_MANUAL)
        assertEquals(null, habit.doneTime(getToday()))
    }

    @Test
    fun testWaitCountsFromTheStepBefore() {
        val today = getToday()
        val steps = listOf(step(0), step(1))
        steps[1].chainWait = 240
        assertEquals(null, readyAt(steps, 1, today))

        log(steps[0], today, Entry.YES_MANUAL, doneAt = 9 * 60)
        assertEquals(13 * 60, readyAt(steps, 1, today))

        log(steps[0], today, Entry.SKIP)
        assertEquals(null, readyAt(steps, 1, today))
    }

    @Test
    fun testWaitAfterAStepDoneAfterMidnight() {
        val today = getToday()
        val steps = listOf(step(0), step(1))
        steps[1].chainWait = 60
        log(steps[0], today, Entry.YES_MANUAL, doneAt = 30)
        assertEquals(24 * 60 + 90, readyAt(steps, 1, today))
    }

    @Test
    fun testSkippedStepsDoNotCount() {
        val today = getToday()
        val steps = listOf(
            step(0, entries = mapOf(today to Entry.YES_MANUAL)),
            step(1, entries = mapOf(today to Entry.SKIP))
        )
        assertEquals(ChainDay(1, 1), chainDay(steps, today, today))
    }
}
