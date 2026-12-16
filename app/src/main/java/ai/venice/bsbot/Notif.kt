package ai.venice.bsbot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

object Notif {
    private const val CH = "bsbot"

    fun build(ctx: Context, text: String): Notification {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH, "бот", NotificationManager.IMPORTANCE_LOW)
        )
        return Notification.Builder(ctx, CH)
            .setContentTitle("BS Bot")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }
}
