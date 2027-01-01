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

package org.isoron.uhabits.receivers

import me.tatarka.inject.annotations.Inject
import org.isoron.platform.time.LocalDate
import org.isoron.platform.time.getCurrentMinutesOfDay
import org.isoron.platform.time.getToday
import org.isoron.uhabits.core.AppScope
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.HabitList
import org.isoron.uhabits.core.models.ModelFactory
import org.isoron.uhabits.core.models.StepState
import org.isoron.uhabits.core.models.chainStatus
import org.isoron.uhabits.core.models.dayMinutes
import org.isoron.uhabits.core.models.sqlite.SQLModelFactory
import org.isoron.uhabits.core.models.stepState
import org.isoron.uhabits.core.models.steps
import org.isoron.uhabits.intents.IntentScheduler
import org.isoron.uhabits.notifications.AndroidNotificationTray

/** Tells when the wait before a chain step is over. */
@Inject
@AppScope
class ChainWaitNotifier(
    private val habitList: HabitList,
    private val modelFactory: ModelFactory,
    private val scheduler: IntentScheduler,
    private val tray: AndroidNotificationTray
) {
    private fun chains() = (modelFactory as? SQLModelFactory)?.chainRepository?.findAll().orEmpty()

    fun hasWaits(): Boolean = habitList.any { it.chain.isNotEmpty() && it.chainWait > 0 }

    /** Sets one alarm for each step that is waiting today and drops those no longer needed. */
    fun scheduleAll() {
        val today = getToday()
        val now = getCurrentMinutesOfDay()
        val waiting = mutableMapOf<Long, Int>()
        for (chain in chains()) {
            val steps = chain.steps(habitList)
            val status = chainStatus(steps, today, now, 1)
            steps.forEachIndexed { i, habit ->
                status.waiting[i]?.let { waiting[habit.id!!] = it - dayMinutes(now) }
            }
        }
        val thisMinute = System.currentTimeMillis() / 60_000L
        for (habit in habitList) {
            val left = waiting[habit.id]
            if (left == null) {
                scheduler.cancelChainReady(habit)
                if (habit.stepState(today) != StepState.PENDING) tray.removeChainReady(habit)
            } else {
                scheduler.scheduleChainReady((thisMinute + left) * 60_000L, habit, today)
            }
        }
    }

    /** Called by the alarm, which may be outdated by now. */
    fun onReady(habit: Habit, date: LocalDate) {
        val chain = chains().firstOrNull { it.uuid == habit.chain } ?: return
        if (habit.isArchived || habit.stepState(date) != StepState.PENDING) return
        tray.showChainReady(habit, chain.name, date)
    }
}
