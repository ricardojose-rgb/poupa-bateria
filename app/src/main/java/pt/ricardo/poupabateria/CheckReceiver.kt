package pt.ricardo.poupabateria

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Recebe o despertador da verificação e passa-o à vigilância. */
class CheckReceiver : BroadcastReceiver() {
    companion object {
        const val EXTRA_PKG = "pkg"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.getStringExtra(EXTRA_PKG) ?: return
        val svc = WatchService.instance ?: return
        val pending = goAsync()
        svc.runCheck(pkg) { pending.finish() }
    }
}
