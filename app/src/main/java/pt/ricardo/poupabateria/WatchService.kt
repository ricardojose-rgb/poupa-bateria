package pt.ricardo.poupabateria

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.AlarmManager
import android.app.PendingIntent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.util.concurrent.Executors

/**
 * Vigia qual é a app aberta (só o nome da app, nada do conteúdo):
 *  - abres uma app adormecida  -> fica livre;
 *  - sais dela                 -> passados X minutos, se não estiver a tocar, volta a dormir;
 *  - ecrã desliga              -> o mesmo;
 *  - liga ao carro             -> as apps marcadas "livre no carro" acordam até desligar.
 */
class WatchService : AccessibilityService() {

    companion object {
        @Volatile var instance: WatchService? = null
        private const val SWEEP_MS = 30 * 60_000L
        private const val PLAYING_RECHECK_MS = 60_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor()
    private val lastBusy = java.util.concurrent.ConcurrentHashMap<String, String>()

    @Volatile private var foreground: String? = null
    @Volatile private var screenOn = true

    private val ignored by lazy {
        setOf(packageName, "com.android.systemui", "android", "com.google.android.projection.gearhead")
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    scheduleAllAwake()
                }
                Intent.ACTION_SCREEN_ON -> screenOn = true
            }
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isCar(intent)) {
                // auscultadores/coluna Bluetooth (não o carro)
                if (intent.action == "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED") {
                    when (intent.getIntExtra("android.bluetooth.profile.extra.STATE", -1)) {
                        2 -> onHeadphones(true)
                        0 -> onHeadphones(false)
                    }
                }
                return
            }
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> onCar(true)
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> onCar(false)
                else -> { // A2DP (som): 2 = ligado, 0 = desligado
                    when (intent.getIntExtra("android.bluetooth.profile.extra.STATE", -1)) {
                        2 -> onCar(true)
                        0 -> onCar(false)
                    }
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val screen = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        ContextCompat.registerReceiver(this, receiver, screen, ContextCompat.RECEIVER_NOT_EXPORTED)
        // Os avisos do Bluetooth vêm do processo do Bluetooth (não do "sistema"): com NOT_EXPORTED
        // nunca chegavam. São avisos protegidos, nenhuma outra app os consegue falsificar.
        val bt = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED")
        }
        ContextCompat.registerReceiver(this, btReceiver, bt, ContextCompat.RECEIVER_EXPORTED)
        // Depois de reiniciar/ligar: rever tudo daqui a pouco e depois de meia em meia hora.
        handler.postDelayed({ sweep() }, 15_000)
        allowExactAlarms()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null || e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (pkg in ignored || pkg == Sleeper.imePackage(this)) return
        if (pkg == foreground) return

        val prev = foreground
        foreground = pkg
        val managed = Sleeper.managed(this)

        if (pkg in managed) {
            cancel(pkg)
            exec.execute {
                if (Shell.waitReady(3000)) Sleeper.wake(this, pkg, "abriste-a")
            }
        }
        if (prev != null && prev in managed) schedule(prev, graceMs())
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        runCatching { unregisterReceiver(receiver) }
        runCatching { unregisterReceiver(btReceiver) }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------- agendamento ----------

    private fun graceMs() = Sleeper.graceMinutes(this) * 60_000L

    private val alarms by lazy { getSystemService(AlarmManager::class.java) }

    private fun checkIntent(pkg: String): PendingIntent = PendingIntent.getBroadcast(
        this, 0,
        Intent(this, CheckReceiver::class.java)
            .setData(Uri.parse("poupa://check/$pkg"))
            .putExtra(CheckReceiver.EXTRA_PKG, pkg),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun cancel(pkg: String) = alarms.cancel(checkIntent(pkg))

    /**
     * Verifica esta app daqui a [delayMs] (substitui uma verificação já marcada).
     * Usa um despertador do sistema: acorda o telemóvel à hora certa mesmo com o ecrã desligado
     * (o temporizador normal parava enquanto o telemóvel dormia, e os 2 min passavam a 8 ou mais).
     */
    fun schedule(pkg: String, delayMs: Long) {
        val pi = checkIntent(pkg)
        alarms.cancel(pi)
        val at = SystemClock.elapsedRealtime() + delayMs
        val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
    }

    /** Chamado pelo despertador. [done] liberta o telemóvel para voltar a dormir. */
    fun runCheck(pkg: String, done: () -> Unit) {
        exec.execute {
            try { check(pkg) } finally { done() }
        }
    }

    /** Pede ao sistema (pelo Shizuku) licença para despertadores à hora exata. */
    private fun allowExactAlarms() {
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) return
        exec.execute {
            if (Shell.waitReady(10_000)) Shell.run("cmd appops set $packageName SCHEDULE_EXACT_ALARM allow")
        }
    }

    private fun scheduleAllAwake() {
        val sleeping = Sleeper.sleeping(this)
        for (p in Sleeper.managed(this)) if (p !in sleeping) schedule(p, graceMs())
    }

    private fun sweep() {
        for (p in Sleeper.managed(this)) {
            if (p != foreground || !screenOn) exec.execute { check(p) }
        }
        handler.postDelayed({ sweep() }, SWEEP_MS)
    }

    /** Decide se a app volta a dormir. Corre na thread de trabalho. */
    private fun check(pkg: String) {
        if (pkg !in Sleeper.managed(this)) return
        if (pkg == foreground && screenOn) return
        if (Sleeper.carFree(this, pkg)) return
        if (!Shell.waitReady(3000)) {
            // Shizuku desligado (ex.: depois de reiniciar o telemóvel): tentar mais tarde.
            schedule(pkg, 5 * 60_000L)
            return
        }
        val busy = Sleeper.busyReason(this, pkg)
        if (busy != null) {
            if (lastBusy[pkg] != busy) Sleeper.log(this, "${Sleeper.label(this, pkg)}: fica livre ($busy)")
            lastBusy[pkg] = busy
            schedule(pkg, PLAYING_RECHECK_MS) // ocupada: deixa estar e volta a ver daqui a 1 min
            return
        }
        lastBusy.remove(pkg)
        Sleeper.sleep(this, pkg, if (screenOn) "saíste dela" else "ecrã desligado")
    }

    // ---------- carro ----------

    @SuppressLint("MissingPermission")
    private fun isCar(intent: Intent): Boolean {
        val car = Sleeper.carDevice(this) ?: return false
        val dev = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        return runCatching { dev?.address }.getOrNull() == car
    }

    @Volatile private var lastCarOn = 0L

    private fun onCar(on: Boolean) {
        val apps = Sleeper.carApps(this).intersect(Sleeper.managed(this))
        if (on) {
            // o Bluetooth às vezes liga/desliga várias vezes seguidas: ignora repetições
            if (Sleeper.carConnected(this) && SystemClock.elapsedRealtime() - lastCarOn < 120_000) return
            lastCarOn = SystemClock.elapsedRealtime()
            Sleeper.setCarConnected(this, true)
            Sleeper.log(this, "Carro ligado")
            for (p in apps) cancel(p)
            exec.execute {
                if (!Shell.waitReady(5000)) {
                    Sleeper.log(this, "Shizuku desligado: não consegui acordar as apps do carro")
                    return@execute
                }
                for (p in apps) Sleeper.wake(this, p, "carro")
                Sleeper.carAutoplay(this)?.let { Sleeper.startPlayback(this, it) }
            }
        } else {
            if (!Sleeper.carConnected(this)) return
            Sleeper.setCarConnected(this, false)
            val at = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(System.currentTimeMillis() + graceMs()))
            Sleeper.log(this, "Carro desligado (verifica às $at)")
            for (p in apps) schedule(p, graceMs())
        }
    }

    private fun onHeadphones(on: Boolean) {
        if (!Sleeper.headphonesFree(this)) return
        val apps = (Sleeper.carApps(this) + listOfNotNull(Sleeper.carAutoplay(this))).intersect(Sleeper.managed(this))
        if (apps.isEmpty()) return
        if (on) {
            Sleeper.log(this, "Auscultadores Bluetooth ligados")
            for (p in apps) cancel(p)
            exec.execute { if (Shell.waitReady(3000)) for (p in apps) if (p in Sleeper.sleeping(this)) Sleeper.wake(this, p, "auscultadores") }
        } else {
            Sleeper.log(this, "Auscultadores Bluetooth desligados")
            // o som demora um instante a sair do Bluetooth: verifica depois do tempo normal
            for (p in apps) schedule(p, graceMs())
        }
    }

    /** Botão "Testar" das Definições: faz o mesmo que ao ligar ao carro. */
    fun testCar() {
        Sleeper.log(this, "Teste do carro")
        exec.execute {
            if (!Shell.waitReady(5000)) return@execute
            Sleeper.carAutoplay(this)?.let { Sleeper.startPlayback(this, it) }
        }
    }
}
