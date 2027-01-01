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

import android.content.Context
import android.view.Gravity
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import me.tatarka.inject.annotations.Inject
import org.isoron.uhabits.R
import org.isoron.uhabits.activities.habits.chains.EditChainActivity
import org.isoron.uhabits.core.models.HabitList
import org.isoron.uhabits.core.preferences.Preferences
import org.isoron.uhabits.core.ui.ThemeSwitcher
import org.isoron.uhabits.core.ui.screens.habits.list.ListHabitsMenuBehavior
import org.isoron.uhabits.inject.ActivityContext
import org.isoron.uhabits.inject.ActivityScope
import org.isoron.uhabits.sync.SyncManager
import org.isoron.uhabits.utils.StyledResources

@Inject
@ActivityScope
class ListHabitsMenu(
    @ActivityContext context: Context,
    private val preferences: Preferences,
    private val themeSwitcher: ThemeSwitcher,
    val behavior: ListHabitsMenuBehavior,
    private val rootView: Lazy<ListHabitsRootView>
) {
    val activity = context as AppCompatActivity
    private var menu: Menu? = null

    fun onCreate(inflater: MenuInflater, menu: Menu) {
        this.menu = menu
        menu.clear()
        inflater.inflate(R.menu.list_habits, menu)
        createSearchBar(menu)
        createMenuItems(menu)
        updateArrows(menu)
    }

    /**
     * Runs a sync round and blocks the whole screen, with a spinner, until it finishes. The other
     * device's changes are on the list when the spinner goes away.
     */
    private fun syncAndWait(direction: SyncManager.Direction) {
        if (!SyncManager(activity).isEnabled) {
            Toast.makeText(activity, R.string.sync_not_set_up, Toast.LENGTH_LONG).show()
            behavior.onViewSettings()
            return
        }
        val padding = (24 * activity.resources.displayMetrics.density).toInt()
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(ProgressBar(activity).apply { isIndeterminate = true })
            addView(
                TextView(activity).apply {
                    setText(R.string.sync_running)
                    textSize = 16f
                    setPadding(padding, 0, 0, 0)
                }
            )
        }
        val dialog = AlertDialog.Builder(activity)
            .setView(content)
            .setCancelable(false)
            .create()
        dialog.show()
        SyncManager.syncWithResult(activity, direction) { summary ->
            try {
                if (dialog.isShowing) dialog.dismiss()
                // A dialog, not a toast: the text is long and stays until read.
                val title = when (direction) {
                    SyncManager.Direction.UPLOAD -> R.string.sync_upload_title
                    SyncManager.Direction.DOWNLOAD -> R.string.sync_download_title
                    SyncManager.Direction.BOTH -> R.string.sync_both
                }
                AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setMessage(summary)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            } catch (e: Exception) {
                // The screen was closed or rotated while syncing; nothing left to show it on.
                Toast.makeText(activity.applicationContext, summary, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun createMenuItems(menu: Menu) {
        val nightModeItem = menu.findItem(R.id.actionToggleNightMode)
        val hideArchivedItem = menu.findItem(R.id.actionHideArchived)
        val hideCompletedItem = menu.findItem(R.id.actionHideCompleted)
        nightModeItem.isChecked = themeSwitcher.isNightMode
        hideArchivedItem.isChecked = !preferences.showArchived
        hideCompletedItem.isChecked = !preferences.showCompleted
        if (preferences.areQuestionMarksEnabled || preferences.isSkipEnabled) {
            hideCompletedItem.title = activity.resources.getString(R.string.hide_entered)
        } else {
            hideCompletedItem.title = activity.resources.getString(R.string.hide_completed)
        }
    }

    private fun createSearchBar(menu: Menu) {
        val searchContainer = menu.findItem(R.id.actionSearchContainer)
        with(searchContainer.actionView as SearchView) {
            queryHint = activity.getString(R.string.search)
            maxWidth = Int.MAX_VALUE
            // The menu is rebuilt on many actions; keep the search bar open if a query is active.
            if (behavior.searchQuery.isNotEmpty()) {
                searchContainer.expandActionView()
                setQuery(behavior.searchQuery, false)
            }
            // Collapsing the bar clears the query, which restores the full list.
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String) = false
                override fun onQueryTextChange(newText: String): Boolean {
                    behavior.onSearchQueryChanged(newText)
                    return true
                }
            })
        }
    }

    private fun updateArrows(menu: Menu) {
        val styledResources = StyledResources(activity)
        val sortManual = menu.findItem(R.id.actionSortManual)
        val sortName = menu.findItem(R.id.actionSortName)
        val sortColor = menu.findItem(R.id.actionSortColor)
        val sortScore = menu.findItem(R.id.actionSortScore)
        val sortStatus = menu.findItem(R.id.actionSortStatus)
        val arrowUp = styledResources.getDrawable(R.attr.iconArrowUp)
        val arrowDown = styledResources.getDrawable(R.attr.iconArrowDown)
        when (preferences.defaultPrimaryOrder) {
            HabitList.Order.BY_NAME_ASC -> sortName.icon = arrowDown
            HabitList.Order.BY_NAME_DESC -> sortName.icon = arrowUp
            HabitList.Order.BY_COLOR_ASC -> sortColor.icon = arrowDown
            HabitList.Order.BY_COLOR_DESC -> sortColor.icon = arrowUp
            HabitList.Order.BY_SCORE_ASC -> sortScore.icon = arrowDown
            HabitList.Order.BY_SCORE_DESC -> sortScore.icon = arrowUp
            HabitList.Order.BY_STATUS_ASC -> sortStatus.icon = arrowDown
            HabitList.Order.BY_STATUS_DESC -> sortStatus.icon = arrowUp
            HabitList.Order.BY_POSITION -> sortManual.icon = arrowUp
        }
    }

    fun onItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.actionToggleNightMode -> {
                behavior.onToggleNightMode()
                return true
            }

            R.id.actionCreateHabit -> {
                behavior.onCreateHabit()
                return true
            }

            R.id.actionNewChain -> {
                activity.startActivity(EditChainActivity.intent(activity, null))
                return true
            }

            R.id.actionSyncUpload -> {
                syncAndWait(SyncManager.Direction.UPLOAD)
                return true
            }

            R.id.actionSyncDownload -> {
                syncAndWait(SyncManager.Direction.DOWNLOAD)
                return true
            }

            R.id.actionSyncBoth -> {
                syncAndWait(SyncManager.Direction.BOTH)
                return true
            }

            R.id.actionSync -> return true

            R.id.actionFAQ -> {
                behavior.onViewFAQ()
                return true
            }

            R.id.actionAbout -> {
                behavior.onViewAbout()
                return true
            }

            R.id.actionSettings -> {
                behavior.onViewSettings()
                return true
            }

            R.id.actionHideArchived -> {
                if (preferences.showArchived) {
                    behavior.onToggleShowArchived()
                } else {
                    rootView.value.listView.keepMiddleRowInPlace { behavior.onToggleShowArchived() }
                }
                activity.invalidateOptionsMenu()
                return true
            }

            R.id.actionHideCompleted -> {
                if (preferences.showCompleted) {
                    behavior.onToggleShowCompleted()
                } else {
                    rootView.value.listView.keepMiddleRowInPlace { behavior.onToggleShowCompleted() }
                }
                activity.invalidateOptionsMenu()
                return true
            }

            R.id.actionSortColor -> {
                behavior.onSortByColor()
                return true
            }

            R.id.actionSortManual -> {
                behavior.onSortByManually()
                return true
            }

            R.id.actionSortName -> {
                behavior.onSortByName()
                return true
            }

            R.id.actionSortScore -> {
                behavior.onSortByScore()
                return true
            }

            R.id.actionSortStatus -> {
                behavior.onSortByStatus()
                return true
            }

            else -> return false
        }
    }
}
