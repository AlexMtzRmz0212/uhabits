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

package org.isoron.uhabits.activities.habits.list.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.os.Build
import android.os.Build.VERSION.SDK_INT
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import org.isoron.platform.gui.toInt
import org.isoron.platform.time.LocalDate
import org.isoron.platform.time.getToday
import org.isoron.uhabits.R
import org.isoron.uhabits.core.models.ChainDay
import org.isoron.uhabits.core.models.Entry
import org.isoron.uhabits.core.preferences.Preferences
import org.isoron.uhabits.core.ui.screens.habits.list.ChainCardState
import org.isoron.uhabits.core.ui.screens.habits.list.ChainStepState
import org.isoron.uhabits.utils.InterfaceUtils.getFontAwesome
import org.isoron.uhabits.utils.currentTheme
import org.isoron.uhabits.utils.dim
import org.isoron.uhabits.utils.dp
import org.isoron.uhabits.utils.formatTime
import org.isoron.uhabits.utils.sres

/** A clock time for a number of minutes since midnight; times past midnight wrap around. */
fun formatMinutes(context: Context, minutes: Int): String =
    formatTime(context, minutes / 60 % 24, minutes % 60).orEmpty()

/**
 * The row of a chain. While its steps are folded away it shows the step whose turn it is, and the
 * button of today belongs to that step.
 */
class ChainCardView(
    context: Context,
    preferences: Preferences,
    checkmarkFactory: CheckmarkButtonViewFactory,
    numberFactory: NumberButtonViewFactory
) : FrameLayout(context), DataOffsetView {

    var onToggle: (Long, LocalDate, Int, String, Float, Float) -> Unit = { _, _, _, _, _, _ -> }
    var onEdit: (Long, LocalDate, Float, Float) -> Unit = { _, _, _, _ -> }

    private val icon: TextView
    private val title: TextView
    private val subtitle: TextView
    private val panel = ChainPanelView(context, preferences, checkmarkFactory, numberFactory)
    val innerFrame: LinearLayout

    fun setState(chain: ChainCardState, open: Boolean, buttonCount: Int) {
        val step = if (open) null else chain.current?.let { chain.steps[it] }
        val color = currentTheme().color(step?.habit?.color ?: chain.color).toInt()
        val current = chain.current?.let { chain.steps[it] }
        val ready = current?.readyAt
            ?.let { resources.getString(R.string.chain_ready_at, formatMinutes(context, it)) }
        icon.text = when {
            !chain.oneStep -> "\uf0c1"
            open -> "\uf078"
            else -> "\uf054"
        }
        icon.setTextColor(color)
        title.text = step?.habit?.name ?: chain.name
        title.setTextColor(color)
        // The time a wait ends goes first, so that a narrow screen does not cut it off.
        subtitle.text = when {
            chain.steps.isEmpty() -> resources.getString(R.string.chain_empty)
            step != null -> if (ready == null) {
                resources.getString(R.string.chain_step_of, chain.name, chain.current!! + 1, chain.steps.size)
            } else {
                "$ready · ${chain.current!! + 1}/${chain.steps.size} · ${chain.name}"
            }
            current == null -> resources.getString(R.string.chain_all_done)
            else -> {
                val next = resources.getString(R.string.chain_next, current.habit.name)
                if (ready == null) next else "$ready · $next"
            }
        }

        panel.onToggle = { date, value, notes ->
            val location = panel.todayLocation()
            onToggle(step!!.habit.id, date, value, notes, location.x, location.y)
        }
        panel.onEdit = { date ->
            val location = panel.todayLocation()
            onEdit(step!!.habit.id, date, location.x, location.y)
        }
        panel.setState(
            ChainPanelState(
                days = chain.days,
                color = currentTheme().color(chain.color).toInt(),
                step = step,
                stepColor = color,
                buttonCount = buttonCount
            )
        )
    }

    override fun setDataOffset(offset: Int) {
        panel.setDataOffset(offset)
    }

    init {
        icon = TextView(context).apply {
            typeface = getFontAwesome(context)
            textSize = 11f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(31f).toInt(), WRAP_CONTENT)
        }
        title = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        subtitle = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            textSize = 11f
            setTextColor(sres.getColor(R.attr.contrast60))
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            addView(title)
            addView(subtitle)
        }
        innerFrame = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            elevation = dp(1f)
            setBackgroundResource(R.drawable.ripple)
            addView(icon)
            addView(column)
            addView(panel)
        }
        clipToPadding = false
        layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        val margin = dp(3f).toInt()
        setPadding(margin, 0, margin, margin)
        addView(innerFrame)
    }
}

class ChainCardViewHolder(itemView: ChainCardView) : RecyclerView.ViewHolder(itemView)

private data class ChainPanelState(
    val days: List<ChainDay?>,
    val color: Int,
    val step: ChainStepState?,
    val stepColor: Int,
    val buttonCount: Int
)

private class ChainPanelView(
    context: Context,
    preferences: Preferences,
    private val checkmarkFactory: CheckmarkButtonViewFactory,
    private val numberFactory: NumberButtonViewFactory
) : ButtonPanelView<FrameLayout>(context, preferences) {

    private var state = ChainPanelState(emptyList(), 0, null, 0, 0)
    private var dataOffset = 0

    var onToggle: (LocalDate, Int, String) -> Unit = { _, _, _ -> }
    var onEdit: (LocalDate) -> Unit = { }

    fun setState(newState: ChainPanelState) {
        state = newState
        if (newState.buttonCount != buttonCount) {
            buttonCount = newState.buttonCount
            inflateButtons()
        }
        setupButtons()
    }

    fun setDataOffset(offset: Int) {
        dataOffset = offset
        setupButtons()
    }

    fun todayLocation(): PointF {
        val button = buttons.firstOrNull() ?: return PointF(0f, 0f)
        val location = IntArray(2)
        button.getLocationInWindow(location)
        val insets = rootWindowInsets
        val xInset = if (SDK_INT >= Build.VERSION_CODES.P) insets?.displayCutout?.safeInsetLeft ?: 0 else 0
        val yInset = if (SDK_INT <= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            insets?.systemWindowInsetTop ?: 0
        } else {
            0
        }
        return PointF(
            (location[0] + button.width / 2 - xInset).toFloat(),
            (location[1] + button.height / 2 - yInset).toFloat()
        )
    }

    override fun createButton() = FrameLayout(context)

    override fun setupButtons() {
        buttons.forEachIndexed { index, cell ->
            val offset = index + dataOffset
            val step = state.step
            cell.removeAllViews()
            cell.alpha = 1f
            if (offset == 0 && step != null) {
                cell.addView(stepButton(step))
                if (step.readyAt != null) cell.alpha = 0.35f
            } else {
                cell.addView(ChainDayCellView(context, state.days.getOrNull(offset), state.color))
            }
        }
    }

    private fun stepButton(step: ChainStepState): View {
        val today = getToday()
        val habit = step.habit
        val value = habit.checkmarks.firstOrNull() ?: Entry.UNKNOWN
        val notes = habit.notes.firstOrNull().orEmpty()
        if (!habit.isNumerical && !habit.isTimeOfDay) {
            return checkmarkFactory.create().also {
                it.setState(CheckmarkButtonState(state.stepColor, value, notes))
                it.onToggle = { newValue, newNotes -> onToggle(today, newValue, newNotes) }
                it.onEdit = { onEdit(today) }
            }
        }
        val minutes = habit.minutes.firstOrNull() ?: -1
        val skipped = value == Entry.SKIP
        return numberFactory.create().also {
            it.setState(
                NumberButtonState(
                    color = state.stepColor,
                    value = when {
                        !habit.isTimeOfDay -> value / 1000.0
                        minutes >= 0 -> 1.0
                        skipped -> Entry.SKIP / 1000.0
                        else -> -1.0
                    },
                    completed = habit.completed.firstOrNull() ?: false,
                    units = if (habit.isTimeOfDay) "" else habit.unit,
                    notes = notes,
                    label = when {
                        !habit.isTimeOfDay -> null
                        minutes >= 0 -> formatMinutes(context, minutes)
                        skipped -> null
                        else -> "--"
                    }
                )
            )
            it.onEdit = { onEdit(today) }
        }
    }
}

/** A day of a whole chain: a check when every step is done, else how many are. */
private class ChainDayCellView(
    context: Context,
    private val day: ChainDay?,
    private val color: Int
) : View(context) {

    private val paint = TextPaint().apply {
        isAntiAlias = true
        textAlign = Paint.Align.CENTER
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resources.getDimensionPixelSize(R.dimen.checkmarkWidth),
            resources.getDimensionPixelSize(R.dimen.checkmarkHeight)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val lowContrast = sres.getColor(R.attr.contrast40)
        val icon = when {
            day == null -> R.string.fa_question
            day.total == 0 -> R.string.fa_skipped
            day.done == day.total -> R.string.fa_check
            else -> null
        }
        paint.typeface = if (icon != null) getFontAwesome(context) else android.graphics.Typeface.DEFAULT_BOLD
        paint.textSize = dim(R.dimen.smallTextSize)
        paint.color = if (day == null || day.total > 0 && day.done == 0) lowContrast else color
        val label = if (icon != null) resources.getString(icon) else "${day!!.done}/${day.total}"
        canvas.drawText(label, width / 2f, height / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
    }
}
