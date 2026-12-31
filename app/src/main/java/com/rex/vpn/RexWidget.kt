package com.rex.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.RemoteViews

/** The wide home screen toggle: state, config and ping, and a big switch. The same tap as the small one. */
class RexWideWidget : RexWidget()

/** Home-screen widget: one tap connects / stops the selected config, without opening the app. */
open class RexWidget : AppWidgetProvider() {
    companion object {
        private const val TOGGLE = "com.rex.vpn.WIDGET_TOGGLE"

        fun refresh(c: Context) {
            val m = AppWidgetManager.getInstance(c) ?: return
            try {
                m.getAppWidgetIds(ComponentName(c, RexWidget::class.java))?.takeIf { it.isNotEmpty() }?.let { m.updateAppWidget(it, view(c)) }
                m.getAppWidgetIds(ComponentName(c, RexWideWidget::class.java))?.takeIf { it.isNotEmpty() }?.let { m.updateAppWidget(it, wide(c)) }
            } catch (e: Throwable) { }   // a launcher problem must never touch the VPN
        }

        /** THE Rex Toggle action (widget click): connect/stop without opening the app.
         *  The long-press shortcut reuses this exact function — no second toggle path. */
        fun toggle(c: Context) {
            if (Core.state != Core.OFF) { TunService.stop(c); refresh(c); return }
            // first time (needs VPN permission) or no config selected -> open the app
            if (Store.selected(c) == null || VpnService.prepare(c) != null) {
                c.startActivity(Intent(c, MainActivity::class.java).setAction(MainActivity.CONNECT).putExtra("rx_token", Store.internalToken(c)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            TunService.start(c)
            Core.go(Core.CONNECTING)
            refresh(c)
        }

        private enum class Look(val word: String, val icon: Int, val mark: Int, val power: Int) {
            OFF("Not connected", R.drawable.ic_toggle_off, R.drawable.w_mark_off, R.drawable.w_power_off),
            WAIT("Connecting…", R.drawable.ic_toggle_wait, R.drawable.w_mark_wait, R.drawable.w_power_wait),
            ON("Connected", R.drawable.ic_toggle_on, R.drawable.w_mark_on, R.drawable.w_power_on),
            LOST("No internet", R.drawable.ic_toggle_lost, R.drawable.w_mark_lost, R.drawable.w_power_lost)
        }
        private fun look() = when (Core.state) {
            Core.ON -> if (Core.noNet || Core.noReply) Look.LOST else Look.ON
            Core.OFF -> Look.OFF
            else -> Look.WAIT
        }

        private fun tap(c: Context) = PendingIntent.getBroadcast(c, 7, Intent(c, RexWidget::class.java).setAction(TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        private fun view(c: Context): RemoteViews {
            Words.use(c)
            val v = RemoteViews(c.packageName, R.layout.widget); val l = look()
            v.setImageViewResource(R.id.w_icon, l.icon)
            v.setTextViewText(R.id.w_label, if (l == Look.OFF) "Rex Toggle" else tr(l.word))
            v.setOnClickPendingIntent(R.id.w_root, tap(c))
            return v
        }

        private fun wide(c: Context): RemoteViews {
            Words.use(c)
            val v = RemoteViews(c.packageName, R.layout.widget_wide); val l = look()
            v.setImageViewResource(R.id.w_icon, l.mark)
            v.setImageViewResource(R.id.w_power, l.power)
            v.setTextViewText(R.id.w_label, tr(l.word))
            val name = (if (Core.state != Core.OFF && Core.name.isNotEmpty()) Core.name else Store.selected(c)?.node?.name ?: "").ifEmpty { "No config yet" }
            val ms = Core.tunnelPingNews?.takeIf { l == Look.ON && it.first == Core.runningId && it.second > 0 }?.second
            v.setTextViewText(R.id.w_line, name + (if (ms != null) " · $ms ms" else ""))
            v.setOnClickPendingIntent(R.id.w_root, tap(c))
            return v
        }
    }

    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        val v = if (this is RexWideWidget) wide(c) else view(c)
        for (id in ids) m.updateAppWidget(id, v)
    }

    override fun onReceive(c: Context, i: Intent) {
        super.onReceive(c, i)
        if (i.action == TOGGLE) toggle(c)
    }
}
