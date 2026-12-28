package com.hishamsiam.appguard

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Dialogs the parent uses to edit a rule and its time windows. */
object RuleDialogs {

    /** Edits one [Rule] in place; [onDone] runs after OK. */
    fun editRule(ctx: Context, title: String, rule: Rule, isApp: Boolean, onDone: () -> Unit) {
        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_rule, null)
        val swAllowed = view.findViewById<Switch>(R.id.swAllowed)
        val swAlways = view.findViewById<Switch>(R.id.swAlways)
        val etMinutes = view.findViewById<EditText>(R.id.etDailyMinutes)
        val windowsList = view.findViewById<LinearLayout>(R.id.windowsList)
        val limits = view.findViewById<View>(R.id.limitsBox)
        val windows = rule.windows.map { it.copy() }.toMutableList()

        swAllowed.isChecked = rule.allowed
        swAlways.isChecked = rule.always
        swAlways.visibility = if (isApp) View.VISIBLE else View.GONE
        etMinutes.setText(if (rule.dailyMinutes > 0) rule.dailyMinutes.toString() else "")
        view.findViewById<View>(R.id.minutesRow).visibility = if (isApp) View.VISIBLE else View.GONE

        fun renderWindows() {
            windowsList.removeAllViews()
            if (windows.isEmpty()) {
                val t = TextView(ctx); t.setText(R.string.windows_any_time); t.setTextColor(ctx.getColor(R.color.text_secondary)); windowsList.addView(t)
            }
            for ((i, w) in windows.withIndex()) {
                val row = LayoutInflater.from(ctx).inflate(R.layout.item_window, windowsList, false)
                row.findViewById<TextView>(R.id.windowText).text = w.describe()
                row.findViewById<Button>(R.id.btnRemove).setOnClickListener { windows.removeAt(i); renderWindows() }
                row.setOnClickListener { editWindow(ctx, w) { nw -> windows[i] = nw; renderWindows() } }
                windowsList.addView(row)
            }
            limits.visibility = if (swAllowed.isChecked && !(isApp && swAlways.isChecked)) View.VISIBLE else View.GONE
        }
        swAllowed.setOnCheckedChangeListener { _, _ -> renderWindows() }
        swAlways.setOnCheckedChangeListener { _, _ -> renderWindows() }
        view.findViewById<Button>(R.id.btnAddWindow).setOnClickListener {
            editWindow(ctx, Window(Window.ALL_DAYS, 16 * 60, 18 * 60)) { nw -> windows.add(nw); renderWindows() }
        }
        renderWindows()

        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setView(view)
            .setPositiveButton(R.string.ok) { _, _ ->
                rule.allowed = swAllowed.isChecked
                rule.always = isApp && swAlways.isChecked
                rule.dailyMinutes = etMinutes.text.toString().toIntOrNull() ?: 0
                rule.windows = windows
                onDone()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Edits one weekly [Window]. */
    fun editWindow(ctx: Context, initial: Window, onDone: (Window) -> Unit) {
        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_window, null)
        val boxes = listOf(R.id.d1, R.id.d2, R.id.d3, R.id.d4, R.id.d5, R.id.d6, R.id.d7).map { view.findViewById<CheckBox>(it) }
        boxes.forEachIndexed { i, cb -> cb.isChecked = initial.days.contains(i + 1) }
        var start = initial.startMin
        var end = initial.endMin
        val btnStart = view.findViewById<Button>(R.id.btnStart)
        val btnEnd = view.findViewById<Button>(R.id.btnEnd)
        fun render() { btnStart.text = Window.hm(start); btnEnd.text = Window.hm(end) }
        btnStart.setOnClickListener { TimePickerDialog(ctx, { _, h, m -> start = h * 60 + m; render() }, start / 60, start % 60, true).show() }
        btnEnd.setOnClickListener { TimePickerDialog(ctx, { _, h, m -> end = h * 60 + m; render() }, end / 60, end % 60, true).show() }
        view.findViewById<Button>(R.id.btnWeekdays).setOnClickListener { boxes.forEachIndexed { i, cb -> cb.isChecked = i < 5 } }
        view.findViewById<Button>(R.id.btnWeekend).setOnClickListener { boxes.forEachIndexed { i, cb -> cb.isChecked = i >= 5 } }
        view.findViewById<Button>(R.id.btnEveryDay).setOnClickListener { boxes.forEach { it.isChecked = true } }
        render()
        AlertDialog.Builder(ctx)
            .setTitle(R.string.window_title)
            .setView(view)
            .setPositiveButton(R.string.ok) { _, _ ->
                val days = boxes.mapIndexedNotNull { i, cb -> if (cb.isChecked) i + 1 else null }.toSet()
                onDone(Window(if (days.isEmpty()) Window.ALL_DAYS else days, start, end))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Lets the parent edit a list of windows (used for device-wide screen time). */
    fun editWindows(ctx: Context, title: String, initial: List<Window>, onDone: (MutableList<Window>) -> Unit) {
        val r = Rule(windows = initial.map { it.copy() }.toMutableList())
        editRule(ctx, title, r, isApp = false) { onDone(r.windows) }
    }
}
