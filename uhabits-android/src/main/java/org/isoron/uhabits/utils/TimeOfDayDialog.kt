package org.isoron.uhabits.utils

import android.app.AlertDialog
import android.content.Context
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.TimePicker
import org.isoron.uhabits.HabitsApplication
import org.isoron.uhabits.R
import org.isoron.uhabits.core.models.Entry
import org.isoron.uhabits.core.models.TimeOfDay

/**
 * Shows the clock for one day of a time-of-day habit. [value] is the day's current entry value, and
 * [onResult] receives the new one: an encoded time, SKIP, or UNKNOWN after "Clear".
 */
fun showTimeEntryDialog(context: Context, value: Int, onResult: (Int) -> Unit) {
    val preferences = (context.applicationContext as HabitsApplication).component.preferences
    showTimeOfDayDialog(
        context,
        TimeOfDay.minutesOrNull(value),
        canClear = value != Entry.UNKNOWN,
        onSkip = if (preferences.isSkipEnabled) ({ onResult(Entry.SKIP) }) else null
    ) { minutes ->
        onResult(minutes?.let { TimeOfDay.encode(it) } ?: Entry.UNKNOWN)
    }
}

/**
 * Shows a time picker starting at [minutes] since midnight, or at the current time if null.
 * [onResult] receives the chosen minutes, or null if the user pressed "Clear". [onSkip] adds a
 * button that skips the day.
 *
 * This is not the system's TimePickerDialog: its buttons came out dark on the dark theme, and it
 * has no room for a fourth one.
 */
fun showTimeOfDayDialog(
    context: Context,
    minutes: Int?,
    canClear: Boolean = minutes != null,
    onSkip: (() -> Unit)? = null,
    onResult: (Int?) -> Unit
) {
    val style = TypedValue()
    context.theme.resolveAttribute(R.attr.timeDialogTheme, style, true)
    val builder = AlertDialog.Builder(context, style.resourceId)
    val view = LayoutInflater.from(builder.context).inflate(R.layout.time_of_day_dialog, null)

    val initial = minutes ?: currentMinutes()
    val picker = view.findViewById<TimePicker>(R.id.timePicker)
    picker.setIs24HourView(DateFormat.is24HourFormat(context))
    picker.hour = initial / 60
    picker.minute = initial % 60

    builder.setView(view)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            // Takes in a time still being typed.
            picker.clearFocus()
            onResult(picker.hour * 60 + picker.minute)
        }
        .setNegativeButton(android.R.string.cancel, null)
    if (canClear) builder.setNeutralButton(R.string.clear) { _, _ -> onResult(null) }
    val dialog = builder.create()

    val skip = view.findViewById<View>(R.id.skipDay)
    if (onSkip != null) {
        skip.visibility = View.VISIBLE
        skip.setOnClickListener {
            onSkip()
            dialog.dismiss()
        }
    }
    dialog.show()

    // The theme alone leaves these dark on the dark theme, so they are coloured here.
    val accent = TypedValue()
    builder.context.theme.resolveAttribute(android.R.attr.colorAccent, accent, true)
    listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)
        .forEach { dialog.getButton(it)?.setTextColor(accent.data) }
}

private fun currentMinutes(): Int {
    val now = java.util.Calendar.getInstance()
    return now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE)
}
