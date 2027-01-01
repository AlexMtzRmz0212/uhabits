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
package org.isoron.uhabits.core.ui.screens.habits.list

import org.isoron.platform.time.getToday
import org.isoron.uhabits.core.models.Chain
import org.isoron.uhabits.core.models.ChainDay
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.HabitList
import org.isoron.uhabits.core.models.HabitList.Order
import org.isoron.uhabits.core.models.HabitMatcher
import org.isoron.uhabits.core.models.PaletteColor
import org.isoron.uhabits.core.models.TimeOfDay
import org.isoron.uhabits.core.models.chainStatus
import org.isoron.uhabits.core.models.doneTime
import org.isoron.uhabits.core.models.steps
import org.isoron.uhabits.core.ui.views.Theme

data class ListHabitsState(
    val items: List<HabitCardState>,
    val hasHabits: Boolean,
    val primaryOrder: Order,
    val secondaryOrder: Order,
    val isSortable: Boolean,
    val checkmarkCount: Int,
    val theme: Theme,
    /** The habits that are steps of these are not in [items]. */
    val chains: List<ChainCardState> = emptyList()
)

object ListHabitsPresenter {
    fun buildState(
        allHabits: HabitList,
        filter: HabitMatcher?,
        primaryOrder: Order,
        secondaryOrder: Order,
        checkmarkCount: Int,
        theme: Theme,
        chains: List<Chain> = emptyList(),
        /** The time of day, in minutes since midnight, which ends the waits of chain steps. */
        now: Int = 0
    ): ListHabitsState {
        val view = allHabits.getFiltered(filter)
        view.primaryOrder = primaryOrder
        view.secondaryOrder = secondaryOrder

        val today = getToday()
        val dateFrom = today.minus(checkmarkCount - 1)
        fun card(habit: Habit): HabitCardState {
            val score = habit.scores[today].value
            val entries = habit.computedEntries.getByInterval(dateFrom, today)
            return HabitCardState(
                id = habit.id!!,
                name = habit.name,
                color = habit.color,
                unit = habit.unit,
                isNumerical = habit.isNumerical,
                archived = habit.isArchived,
                score = score,
                checkmarks = entries.map { it.value },
                completed = entries.map { it.completed },
                notes = entries.map { it.notes },
                category = habit.effectiveCategory,
                isTimeOfDay = habit.isTimeOfDay,
                minutes = if (habit.isTimeOfDay) {
                    habit.originalEntries.getByInterval(dateFrom, today)
                        .map { TimeOfDay.minutesOrNull(it.value) ?: -1 }
                } else {
                    emptyList()
                }
            )
        }

        val items = mutableListOf<HabitCardState>()
        val chainCards = mutableListOf<ChainCardState>()
        val byUuid = chains.associateBy { it.uuid }
        if (byUuid.isEmpty()) {
            for (habit in view) if (habit.id != null) items.add(card(habit))
        } else {
            // A chain takes the place of its first habit, even if that one is hidden.
            val all = allHabits.getFiltered(HabitMatcher(isArchivedAllowed = true))
            all.primaryOrder = primaryOrder
            all.secondaryOrder = secondaryOrder
            val shown = view.mapNotNull { it.id }.toSet()
            val listed = mutableSetOf<String>()

            fun addChain(chain: Chain, category: String) {
                val steps = chain.steps(all)
                val status = chainStatus(steps, today, now, checkmarkCount)
                val text = filter?.searchQuery?.trim().orEmpty()
                val visible = when {
                    text.isNotEmpty() ->
                        chain.name.contains(text, ignoreCase = true) || steps.any { filter!!.matches(it) }
                    filter == null || filter.isCompletedAllowed && filter.isEnteredAllowed -> true
                    else -> status.current != null || steps.isEmpty()
                }
                if (!visible) return
                val cards = steps.map { card(it) }
                chainCards.add(
                    ChainCardState(
                        uuid = chain.uuid,
                        name = chain.name,
                        category = category,
                        color = cards.firstOrNull()?.color ?: PaletteColor(DEFAULT_CHAIN_COLOR),
                        oneStep = chain.oneStepAtATime,
                        steps = cards.mapIndexed { i, it ->
                            ChainStepState(it, status.locked[i], status.waiting[i], steps[i].doneTime(today))
                        },
                        days = status.days,
                        current = status.current,
                        before = items.size
                    )
                )
            }

            for (habit in all) {
                val chain = byUuid[habit.chain]?.takeIf { !habit.isArchived }
                if (chain == null) {
                    if (habit.id in shown) items.add(card(habit))
                } else if (listed.add(chain.uuid)) {
                    addChain(chain, habit.effectiveCategory)
                }
            }
            for (chain in chains) if (chain.uuid !in listed) addChain(chain, "")
        }
        return ListHabitsState(
            items = items,
            hasHabits = !allHabits.isEmpty,
            primaryOrder = primaryOrder,
            secondaryOrder = secondaryOrder,
            isSortable = primaryOrder == Order.BY_POSITION,
            checkmarkCount = checkmarkCount,
            theme = theme,
            chains = chainCards
        )
    }

    private const val DEFAULT_CHAIN_COLOR = 19
}

data class ChainCardState(
    val uuid: String,
    val name: String,
    val category: String,
    val color: PaletteColor,
    val oneStep: Boolean,
    val steps: List<ChainStepState>,
    val days: List<ChainDay?>,
    /** The index of the step whose turn it is today, or null when all have been passed. */
    val current: Int?,
    /** The chain is listed before the item at this index. */
    val before: Int
)

data class ChainStepState(
    val habit: HabitCardState,
    val locked: List<Boolean>,
    /** When today's wait ends, while it lasts, in minutes since midnight. */
    val readyAt: Int?,
    /** When the step was done today, in minutes since midnight. */
    val doneAt: Int?
)

data class HabitCardState(
    val id: Long,
    val name: String,
    val color: PaletteColor,
    val unit: String,
    val isNumerical: Boolean,
    val archived: Boolean,
    val score: Double,
    val checkmarks: List<Int>,
    val completed: List<Boolean>,
    val notes: List<String>,
    val category: String,
    val isTimeOfDay: Boolean = false,
    /** For time-of-day habits: minutes since midnight of each entry, or -1 if none. */
    val minutes: List<Int> = emptyList()
)
