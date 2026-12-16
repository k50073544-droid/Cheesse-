package ai.venice.bsbot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

/** Сообщает, что пропатченная игра встала — после этого можно запускать бой. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED -> Unit
            else -> return
        }
        val pkg = intent.data?.schemeSpecificPart ?: return
        if (pkg == ctx.packageName) return
        Toast.makeText(ctx, "Установлено: $pkg", Toast.LENGTH_LONG).show()
    }
}
