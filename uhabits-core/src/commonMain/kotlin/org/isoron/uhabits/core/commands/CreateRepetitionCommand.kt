/*
 * Copyright (C) 2016-2025 Álinson Santos Xavier <git@axavier.org>
 *
 * This file is part of Loop Habit Tracker.
 *
 * Loop Habit Tracker is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * Loop Habit Tracker is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.isoron.uhabits.core.commands

import org.isoron.platform.time.LocalDate
import org.isoron.platform.time.getCurrentMinutesOfDay
import org.isoron.platform.time.getToday
import org.isoron.uhabits.core.models.Entry
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.HabitList

data class CreateRepetitionCommand(
    val habitList: HabitList,
    val habit: Habit,
    val date: LocalDate,
    val value: Int,
    val notes: String,
    /** Corrects the time a chain step was checked. Null leaves it to the command. */
    val doneAt: Int? = null
) : Command {
    override fun run() {
        val entries = habit.originalEntries
        entries.add(Entry(date, value, notes, doneAt = doneAt ?: timeOfCheck()))
        habit.recompute()
        habitList.resort()
    }

    /**
     * The time to keep with the entry, for the wait before the next step of a chain. A day filled
     * in afterwards has no known time, and changing only the note keeps the one there was.
     */
    private fun timeOfCheck(): Int? {
        // Time of day habits hold their time in the value.
        if (habit.chain.isEmpty() || habit.isTimeOfDay) return null
        if (value == Entry.UNKNOWN || value == Entry.SKIP) return null
        if (!habit.isNumerical && value == Entry.NO) return null
        val old = habit.originalEntries.get(date)
        if (old.value == value) return old.doneAt
        if (habit.isNumerical && old.value != Entry.UNKNOWN && habit.isCompletedOn(date)) return old.doneAt
        return if (date == getToday()) getCurrentMinutesOfDay() else null
    }
}
