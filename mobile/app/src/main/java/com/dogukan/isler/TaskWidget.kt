package com.dogukan.isler

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.launch

class TaskWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        context.app.scope.launch { try { refresh(context) } finally { pending.finish() } }
    }

    companion object {
        suspend fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val widget = ComponentName(context, TaskWidget::class.java)
            if (manager.getAppWidgetIds(widget).isEmpty()) return

            val tasks = context.app.dao.forWidget()
            val items = RemoteViews.RemoteCollectionItems.Builder().setHasStableIds(true).setViewTypeCount(1)
            for (task in tasks) items.addItem(task.id.hashCode().toLong(), RemoteViews(context.packageName, R.layout.widget_item).apply {
                setTextViewText(R.id.item_title, if (task.important) "❗ ${task.title}" else task.title)
                setTextViewText(R.id.item_time, task.remindAt?.let(::formatWhen).orEmpty())
                setViewVisibility(R.id.item_time, if (task.remindAt == null) View.GONE else View.VISIBLE)
                setOnClickFillInIntent(R.id.item_root, Intent().putExtra(Reminders.EXTRA_ID, task.id))
            })

            fun open(code: Int, intent: Intent, mutability: Int = PendingIntent.FLAG_IMMUTABLE) =
                PendingIntent.getActivity(context, code, intent, mutability or PendingIntent.FLAG_UPDATE_CURRENT)

            manager.updateAppWidget(widget, RemoteViews(context.packageName, R.layout.widget).apply {
                setRemoteAdapter(R.id.widget_list, items.build())
                setViewVisibility(R.id.widget_empty, if (tasks.isEmpty()) View.VISIBLE else View.GONE)
                // Mutable only because each row fills in its task id; the target activity is fixed.
                setPendingIntentTemplate(R.id.widget_list, open(1, Intent(context, EditorActivity::class.java), PendingIntent.FLAG_MUTABLE))
                setOnClickPendingIntent(R.id.widget_title, open(2, Intent(context, MainActivity::class.java)))
                setOnClickPendingIntent(R.id.widget_add, open(3, Intent(context, EditorActivity::class.java).setAction("new")))
                setOnClickPendingIntent(R.id.widget_voice, open(4, Intent(context, EditorActivity::class.java).setAction(EditorActivity.ACTION_VOICE)))
            })
        }
    }
}
