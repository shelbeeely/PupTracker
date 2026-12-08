package com.puptracker.app.widgets

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.os.Bundle
import com.puptracker.app.R

/**
 * Lets the user choose which partner a ClickerWidget instance targets.
 */
class WidgetPickActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val a = ClickerWidget.targets(this)
        val ids = Array(a.length()) { "" }
        val names = Array(a.length()) { "?" }
        val now = ClickerWidget.target(this, widgetId)
        var checked = -1
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i)
            ids[i] = o?.optString("id") ?: ""
            names[i] = o?.optString("name", "Partner") ?: "?"
            if (now != null && ids[i] == now.optString("id")) checked = i
        }
        val b = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.widget_pick_title)
            .setOnCancelListener { finish() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
        if (ids.isEmpty()) {
            b.setMessage("Nobody to click yet. Pair with a partner or pick the organizer role.")
        } else {
            b.setSingleChoiceItems(names, checked) { d, w ->
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    ClickerWidget.pick(this, widgetId, ids[w])
                }
                Widgets.updateAll(this)
                d.dismiss()
                finish()
            }
        }
        b.show()
    }
}
