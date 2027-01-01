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

package org.isoron.uhabits.activities.habits.list

import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import android.view.Menu
import android.view.MenuItem
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import me.tatarka.inject.annotations.Inject
import org.isoron.platform.time.getCurrentMinutesOfDay
import org.isoron.platform.time.getToday
import org.isoron.uhabits.R
import org.isoron.uhabits.activities.habits.list.views.HabitCardListAdapter
import org.isoron.uhabits.activities.habits.list.views.HabitCardListController
import org.isoron.uhabits.core.commands.CommandRunner
import org.isoron.uhabits.core.commands.CreateRepetitionCommand
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.HabitList
import org.isoron.uhabits.core.models.StepState
import org.isoron.uhabits.core.models.doneTime
import org.isoron.uhabits.core.models.stepState
import org.isoron.uhabits.core.preferences.Preferences
import org.isoron.uhabits.core.ui.NotificationTray
import org.isoron.uhabits.core.ui.screens.habits.list.ListHabitsSelectionMenuBehavior
import org.isoron.uhabits.inject.ActivityContext
import org.isoron.uhabits.inject.ActivityScope

@Inject
@ActivityScope
class ListHabitsSelectionMenu(
    @ActivityContext context: Context,
    private val listAdapter: HabitCardListAdapter,
    var commandRunner: CommandRunner,
    private val prefs: Preferences,
    private val behavior: ListHabitsSelectionMenuBehavior,
    private val listController: Lazy<HabitCardListController>,
    private val notificationTray: NotificationTray,
    private val habitList: HabitList
) : ActionMode.Callback {

    val activity = (context as AppCompatActivity)

    var activeActionMode: ActionMode? = null

    fun onSelectionStart() {
        activity.startSupportActionMode(this)
    }

    fun onSelectionChange() {
        activeActionMode?.invalidate()
    }

    fun onSelectionFinish() {
        activeActionMode?.finish()
    }

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        activeActionMode = mode
        activity.menuInflater.inflate(R.menu.list_habits_selection, menu)
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
        val itemEdit = menu.findItem(R.id.action_edit_habit)
        val itemColor = menu.findItem(R.id.action_color)
        val itemArchive = menu.findItem(R.id.action_archive_habit)
        val itemUnarchive = menu.findItem(R.id.action_unarchive_habit)
        val itemNotify = menu.findItem(R.id.action_notify)

        itemColor.isVisible = true
        itemEdit.isVisible = behavior.canEdit()
        itemArchive.isVisible = behavior.canArchive()
        itemUnarchive.isVisible = behavior.canUnarchive()
        itemNotify.isVisible = prefs.isDeveloper
        menu.findItem(R.id.action_done_time).isVisible = stepDoneToday() != null
        activeActionMode?.title = listAdapter.selected.size.toString()
        return true
    }

    /** The selected habit, if its time can be corrected: a single chain step done today. */
    private fun stepDoneToday(): Habit? {
        val habit = listAdapter.getSelected().singleOrNull() ?: return null
        if (habit.chain.isEmpty() || habit.isTimeOfDay) return null
        return habit.takeIf { it.stepState(getToday()) == StepState.DONE }
    }

    private fun pickDoneTime(habit: Habit) {
        val today = getToday()
        val entry = habit.originalEntries.get(today)
        val initial = habit.doneTime(today) ?: getCurrentMinutesOfDay()
        TimePickerDialog(
            activity,
            { _, hour, minute ->
                commandRunner.run(
                    CreateRepetitionCommand(habitList, habit, today, entry.value, entry.notes, hour * 60 + minute)
                )
                listController.value.onSelectionFinished()
            },
            initial / 60,
            initial % 60,
            DateFormat.is24HourFormat(activity)
        ).show()
    }

    override fun onDestroyActionMode(mode: ActionMode?) {
        listController.value.onSelectionFinished()
    }

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_edit_habit -> {
                behavior.onEditHabits()
                return true
            }

            R.id.action_archive_habit -> {
                behavior.onArchiveHabits()
                return true
            }

            R.id.action_unarchive_habit -> {
                behavior.onUnarchiveHabits()
                return true
            }

            R.id.action_categorize -> {
                behavior.onChangeCategory()
                return true
            }

            R.id.action_delete -> {
                behavior.onDeleteHabits()
                return true
            }

            R.id.action_color -> {
                behavior.onChangeColor()
                return true
            }

            R.id.action_done_time -> {
                stepDoneToday()?.let { pickDoneTime(it) }
                return true
            }

            R.id.action_notify -> {
                for (h in listAdapter.getSelected())
                    notificationTray.show(h, getToday(), 0)
                return true
            }

            else -> return false
        }
    }
}
