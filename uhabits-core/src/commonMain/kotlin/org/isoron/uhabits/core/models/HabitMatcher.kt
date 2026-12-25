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
package org.isoron.uhabits.core.models

data class HabitMatcher(
    val isArchivedAllowed: Boolean = false,
    val isReminderRequired: Boolean = false,
    val isCompletedAllowed: Boolean = true,
    val isEnteredAllowed: Boolean = true,
    val searchQuery: String = ""
) {
    fun matches(habit: Habit): Boolean {
        if (isReminderRequired && !habit.hasReminder()) return false
        val q = searchQuery.trim()
        // A search looks through everything: what is hidden from the list can still be found.
        if (q.isNotEmpty()) {
            return listOf(habit.name, habit.question, habit.description, habit.category)
                .any { it.contains(q, ignoreCase = true) }
        }
        if (!isArchivedAllowed && habit.isArchived) return false
        if (!isCompletedAllowed && habit.isCompletedToday()) return false
        if (!isEnteredAllowed && habit.isEnteredToday()) return false
        return true
    }

    companion object {
        val WITH_ALARM = HabitMatcher(
            isArchivedAllowed = true,
            isReminderRequired = true
        )
    }
}
