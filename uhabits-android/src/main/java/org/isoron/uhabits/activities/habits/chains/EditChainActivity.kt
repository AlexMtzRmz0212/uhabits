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

package org.isoron.uhabits.activities.habits.chains

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.isoron.uhabits.HabitsApplication
import org.isoron.uhabits.R
import org.isoron.uhabits.activities.AndroidThemeSwitcher
import org.isoron.uhabits.core.commands.DeleteChainCommand
import org.isoron.uhabits.core.commands.SaveChainCommand
import org.isoron.uhabits.core.models.Chain
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.sqlite.SQLModelFactory
import org.isoron.uhabits.core.models.steps
import org.isoron.uhabits.databinding.ActivityEditChainBinding
import org.isoron.uhabits.inject.HabitsApplicationComponent
import org.isoron.uhabits.utils.InterfaceUtils.getFontAwesome
import org.isoron.uhabits.utils.applyBottomInset
import org.isoron.uhabits.utils.applyRootViewInsets
import org.isoron.uhabits.utils.applyToolbarInsets
import org.isoron.uhabits.utils.dp
import org.isoron.uhabits.utils.sres

/** Creates a chain, or edits one. Nothing changes until Save. */
class EditChainActivity : AppCompatActivity() {

    private lateinit var component: HabitsApplicationComponent
    private lateinit var binding: ActivityEditChainBinding
    private val chainRepository
        get() = (component.modelFactory as SQLModelFactory).chainRepository

    /** Null while creating a chain. */
    private var uuid: String? = null
    private var oneStep = true
    private val stepIds = mutableListOf<Long>()

    /** Minutes to wait before a step, by habit id. */
    private val waits = mutableMapOf<Long, Int>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        component = (application as HabitsApplication).component
        AndroidThemeSwitcher(this, component.preferences).apply()

        binding = ActivityEditChainBinding.inflate(layoutInflater)
        binding.root.applyRootViewInsets()
        binding.root.applyBottomInset()
        binding.toolbar.applyToolbarInsets()
        setContentView(binding.root)

        uuid = intent.getStringExtra(EXTRA_UUID)
        val chain = uuid?.let { chainRepository.find(it) }
        if (uuid != null && chain == null) {
            finish()
            return
        }
        if (chain != null) {
            binding.toolbar.setTitle(R.string.edit_chain)
        }

        if (state != null) {
            oneStep = state.getBoolean("oneStep")
            state.getLongArray("stepIds")!!.forEach { stepIds.add(it) }
            val minutes = state.getIntArray("waits")!!
            stepIds.forEachIndexed { i, id -> waits[id] = minutes[i] }
        } else if (chain != null) {
            oneStep = chain.oneStepAtATime
            binding.nameInput.setText(chain.name)
            for (habit in chain.steps(component.habitList)) {
                stepIds.add(habit.id!!)
                waits[habit.id!!] = habit.chainWait
            }
        }

        binding.toolbar.inflateMenu(R.menu.edit_chain)
        binding.toolbar.menu.findItem(R.id.actionDeleteChain).isVisible = chain != null
        binding.toolbar.setOnMenuItemClickListener { onMenuItem(it) }
        binding.buttonAdd.setOnClickListener { showAddHabit() }
        showMode()
        showSteps()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("oneStep", oneStep)
        outState.putLongArray("stepIds", stepIds.toLongArray())
        outState.putIntArray("waits", stepIds.map { waits[it] ?: 0 }.toIntArray())
    }

    private fun onMenuItem(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.actionSaveChain -> save()
            R.id.actionShowAll -> {
                oneStep = false
                showMode()
            }
            R.id.actionShowOne -> {
                oneStep = true
                showMode()
            }
            R.id.actionDeleteChain -> confirmDelete()
            else -> return false
        }
        return true
    }

    private fun showMode() {
        val current = if (oneStep) R.id.actionShowOne else R.id.actionShowAll
        binding.toolbar.menu.findItem(current).isChecked = true
        binding.modeLabel.setText(if (oneStep) R.string.chain_show_one else R.string.chain_show_all)
    }

    private fun steps(): List<Habit> = stepIds.mapNotNull { component.habitList.getById(it) }

    private fun showSteps() {
        binding.steps.removeAllViews()
        val habits = steps()
        habits.forEachIndexed { index, habit ->
            if (index > 0) binding.steps.addView(waitLabel(habit.id!!))
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(
                TextView(this).apply {
                    text = "${index + 1}.  ${habit.name}"
                    textSize = 16f
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            row.addView(button("\uf062", R.string.chain_move_up, index > 0) { move(index, index - 1) })
            row.addView(
                button("\uf063", R.string.chain_move_down, index < habits.lastIndex) { move(index, index + 1) }
            )
            row.addView(
                button("\uf00d", R.string.chain_remove, true) {
                    stepIds.remove(habit.id)
                    showSteps()
                }
            )
            binding.steps.addView(row)
        }
    }

    private fun button(glyph: String, label: Int, visible: Boolean, onClick: () -> Unit) =
        TextView(this).apply {
            text = glyph
            typeface = getFontAwesome(context)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(sres.getColor(R.attr.contrast60))
            contentDescription = getString(label)
            layoutParams = LinearLayout.LayoutParams(dp(44f).toInt(), dp(48f).toInt())
            visibility = if (visible) View.VISIBLE else View.INVISIBLE
            setOnClickListener { onClick() }
        }

    private fun waitLabel(id: Long) = TextView(this).apply {
        val minutes = waits[id] ?: 0
        text = if (minutes == 0) {
            getString(R.string.chain_add_wait)
        } else {
            getString(R.string.chain_wait, formatWait(minutes))
        }
        textSize = 13f
        gravity = Gravity.CENTER_VERTICAL
        setTextColor(sres.getColor(if (minutes == 0) R.attr.contrast60 else R.attr.contrast80))
        setPadding(dp(20f).toInt(), 0, dp(20f).toInt(), 0)
        minHeight = dp(40f).toInt()
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener { showWait(id) }
    }

    private fun formatWait(minutes: Int): String = listOfNotNull(
        (minutes / 60).takeIf { it > 0 }?.let { "$it h" },
        (minutes % 60).takeIf { it > 0 }?.let { "$it min" }
    ).joinToString(" ")

    private fun move(from: Int, to: Int) {
        stepIds.add(to, stepIds.removeAt(from))
        showSteps()
    }

    private fun showWait(id: Long) {
        val initial = waits[id] ?: 0
        fun input(value: Int, hint: Int) = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setHint(hint)
            if (value > 0) setText(value.toString())
        }
        val hours = input(initial / 60, R.string.chain_hours)
        val minutes = input(initial % 60, R.string.chain_minutes)
        val content = LinearLayout(this).apply {
            setPadding(dp(20f).toInt(), dp(8f).toInt(), dp(20f).toInt(), 0)
            addView(hours, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(minutes, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.chain_wait_title)
            .setView(content)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val h = (hours.text.toString().toIntOrNull() ?: 0).coerceIn(0, 23)
                val m = (minutes.text.toString().toIntOrNull() ?: 0).coerceIn(0, 59)
                waits[id] = h * 60 + m
                showSteps()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAddHabit() {
        val chains = chainRepository.findAll().map { it.uuid }.toSet()
        val candidates = component.habitList.filter {
            !it.isArchived && it.id !in stepIds && (it.chain == uuid || it.chain !in chains)
        }
        if (candidates.isEmpty()) {
            AlertDialog.Builder(this)
                .setMessage(R.string.chain_no_habits_left)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        // Habits join in the order they are ticked.
        val picked = mutableListOf<Long>()
        AlertDialog.Builder(this)
            .setTitle(R.string.chain_add_habit)
            .setMultiChoiceItems(candidates.map { it.name }.toTypedArray(), null) { _, i, checked ->
                if (checked) picked.add(candidates[i].id!!) else picked.remove(candidates[i].id!!)
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                stepIds.addAll(picked)
                showSteps()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun save() {
        val name = binding.nameInput.text.toString().trim()
        if (name.isEmpty()) {
            binding.nameInput.error = getString(R.string.chain_name_required)
            return
        }
        val habits = steps()
        if (habits.isEmpty()) {
            showAddHabit()
            return
        }
        val base = uuid?.let { Chain(uuid = it) } ?: Chain()
        component.commandRunner.run(
            SaveChainCommand(
                chainRepository,
                component.habitList,
                base.copy(name = name, oneStepAtATime = oneStep),
                habits,
                habits.map { waits[it.id] ?: 0 }
            )
        )
        finish()
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle(R.string.chain_delete)
            .setMessage(R.string.chain_delete_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                component.commandRunner.run(DeleteChainCommand(chainRepository, component.habitList, uuid!!))
                finish()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        private const val EXTRA_UUID = "chain"

        /** Opens the chain [uuid], or a new one if null. */
        fun intent(context: Context, uuid: String?): Intent =
            Intent(context, EditChainActivity::class.java).putExtra(EXTRA_UUID, uuid)
    }
}
