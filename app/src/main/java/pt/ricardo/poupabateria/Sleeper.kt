package pt.ricardo.poupabateria

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "Adormecer" uma app = parar já (force-stop) + proibir o segundo plano (o mesmo que "Restrita"
 * nas definições da bateria) + pô-la no grupo de espera mais restrito.
 * Fica assim até a abrires; ao abrir, volta tudo ao normal.
 */
object Sleeper {

    private const val PREFS = "poupa"
    private const val K_MANAGED = "managed"
    private const val K_SLEEPING = "sleeping"
    private const val K_CAR_APPS = "car_apps"
    private const val K_CAR_DEVICE = "car_device"
    private const val K_CAR_DEVICE_NAME = "car_device_name"
    private const val K_CAR_ON = "car_on"
    private const val K_GRACE = "grace_min"
    private const val K_LOG = "log"

    /** Apps que nunca devem ser adormecidas (partiam o telemóvel, o carro ou esta própria app). */
    private val PROTECTED = setOf(
        BuildConfigPkg.SELF,
        "moe.shizuku.privileged.api",
        "android",
        "com.android.systemui",
        "com.android.phone",
        "com.android.settings",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.projection.gearhead", // Android Auto
        "com.google.android.apps.nexuslauncher",
        "com.google.android.inputmethod.latin",
        "com.google.android.dialer",
        "com.google.android.apps.messaging",
    )

    /** Apps de música que por defeito ficam livres no carro. */
    private val CAR_DEFAULT = setOf("com.unicornsonlsd.finamp")

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun getSet(c: Context, key: String): Set<String> =
        prefs(c).getStringSet(key, emptySet())?.toSet() ?: emptySet()

    private fun editSet(c: Context, key: String, pkg: String, add: Boolean) {
        synchronized(this) {
            val s = getSet(c, key).toMutableSet()
            if (add) s.add(pkg) else s.remove(pkg)
            prefs(c).edit().putStringSet(key, s).apply()
        }
    }

    fun managed(c: Context) = getSet(c, K_MANAGED)
    fun sleeping(c: Context) = getSet(c, K_SLEEPING)
    fun carApps(c: Context) = getSet(c, K_CAR_APPS)

    fun isProtected(c: Context, pkg: String): Boolean {
        if (pkg in PROTECTED || pkg == c.packageName) return true
        if (pkg == homePackage(c) || pkg == imePackage(c)) return true
        return false
    }

    fun graceMinutes(c: Context) = prefs(c).getInt(K_GRACE, 2)
    fun setGraceMinutes(c: Context, m: Int) = prefs(c).edit().putInt(K_GRACE, m.coerceIn(1, 30)).apply()

    fun carDevice(c: Context): String? = prefs(c).getString(K_CAR_DEVICE, null)
    fun carDeviceName(c: Context): String? = prefs(c).getString(K_CAR_DEVICE_NAME, null)
    fun setCarDevice(c: Context, address: String?, name: String?) =
        prefs(c).edit().putString(K_CAR_DEVICE, address).putString(K_CAR_DEVICE_NAME, name).apply()

    fun carConnected(c: Context) = prefs(c).getBoolean(K_CAR_ON, false)
    fun setCarConnected(c: Context, on: Boolean) = prefs(c).edit().putBoolean(K_CAR_ON, on).apply()

    fun setCarApp(c: Context, pkg: String, on: Boolean) = editSet(c, K_CAR_APPS, pkg, on)

    /** Livre agora por estar no carro? */
    fun carFree(c: Context, pkg: String) = carConnected(c) && pkg in carApps(c)

    // ---------- gerir a lista ----------

    fun manage(c: Context, pkg: String) {
        editSet(c, K_MANAGED, pkg, true)
        if (pkg in CAR_DEFAULT) setCarApp(c, pkg, true)
        log(c, "${label(c, pkg)}: passou a ser gerida")
    }

    /** Tira da lista e devolve a app ao normal. */
    fun unmanage(c: Context, pkg: String) {
        editSet(c, K_MANAGED, pkg, false)
        editSet(c, K_CAR_APPS, pkg, false)
        wake(c, pkg, "tirada da lista")
    }

    // ---------- acções ----------

    fun sleep(c: Context, pkg: String, why: String): Boolean {
        if (!Shell.safePkg(pkg) || isProtected(c, pkg)) return false
        val r = Shell.run(
            "am force-stop $pkg; " +
                "cmd appops set $pkg RUN_ANY_IN_BACKGROUND ignore; " +
                "am set-standby-bucket $pkg restricted"
        )
        if (!Shell.granted()) return false
        editSet(c, K_SLEEPING, pkg, true)
        log(c, "${label(c, pkg)}: a dormir ($why)" + if (r.err.isNotBlank()) " — ${r.err.trim().take(80)}" else "")
        return true
    }

    fun wake(c: Context, pkg: String, why: String): Boolean {
        if (!Shell.safePkg(pkg)) return false
        Shell.run(
            "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow; " +
                "am set-standby-bucket $pkg active"
        )
        if (!Shell.granted()) return false
        val was = pkg in sleeping(c)
        editSet(c, K_SLEEPING, pkg, false)
        if (was) log(c, "${label(c, pkg)}: livre ($why)")
        return true
    }

    /**
     * A app está a fazer alguma coisa que não se deve cortar? Devolve o motivo, ou null se pode dormir.
     * Usa três sinais, porque basta um falhar para a música parar:
     *  1) sessão multimédia a tocar; 2) som a sair dessa app; 3) serviço em primeiro plano ativo
     *  (os leitores de música mantêm um enquanto tocam).
     */
    fun busyReason(c: Context, pkg: String): String? {
        if (!Shell.safePkg(pkg)) return null
        if (pkg in playingPackages()) return "a tocar"
        if (audioActive(c, pkg)) return "som ativo"
        val svc = Shell.run("dumpsys activity services $pkg")
        if (!svc.ok && svc.out.isBlank()) return "sem confirmação" // na dúvida, não corta
        if (svc.out.contains("isForeground=true")) return "serviço ativo"
        return null
    }

    /** Há som a sair desta app agora? (lista de leitores de áudio do sistema) */
    private fun audioActive(c: Context, pkg: String): Boolean {
        val uid = runCatching { c.packageManager.getApplicationInfo(pkg, 0).uid }.getOrNull() ?: return false
        val out = Shell.run("dumpsys audio").out
        return out.lineSequence().any { line ->
            line.contains("u/pid:$uid/") && line.contains("state:started")
        }
    }

    /** Apps que estão agora a tocar (música, podcast…), pelo estado das sessões multimédia. */
    fun playingPackages(): Set<String> {
        val out = Shell.run("dumpsys media_session").out
        val res = mutableSetOf<String>()
        var cur: String? = null
        val stateRe = Regex("""PlaybackState \{state=([A-Za-z_]*)\(?(\d*)""")
        for (raw in out.lineSequence()) {
            val t = raw.trim()
            if (t.startsWith("package=")) {
                cur = t.removePrefix("package=").trim()
            } else if (cur != null && t.contains("PlaybackState {state=")) {
                val m = stateRe.find(t) ?: continue
                val name = m.groupValues[1].uppercase()
                val num = m.groupValues[2].ifEmpty { if (name.all { it.isDigit() }) name else "" }
                val playing = num in setOf("3", "4", "5", "6", "8") ||
                    name in setOf("PLAYING", "BUFFERING", "FAST_FORWARDING", "REWINDING", "CONNECTING")
                if (playing) res.add(cur)
            }
        }
        return res
    }

    // ---------- vigilância (acessibilidade) ----------

    fun watchComponent(c: Context) = ComponentName(c, WatchService::class.java)

    fun accessibilityOn(c: Context): Boolean {
        val v = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = watchComponent(c)
        return v.split(':').any { ComponentName.unflattenFromString(it.trim()) == me }
    }

    /** Liga a vigilância através do Shizuku (evita o passo das "definições restritas"). */
    fun enableAccessibility(c: Context): Boolean {
        val me = watchComponent(c).flattenToString()
        val cur = Shell.run("settings get secure enabled_accessibility_services").out.trim()
        val list = when {
            cur.isEmpty() || cur == "null" -> me
            cur.split(':').any { ComponentName.unflattenFromString(it.trim()) == watchComponent(c) } -> cur
            else -> "$cur:$me"
        }
        Shell.run("settings put secure enabled_accessibility_services '$list'; settings put secure accessibility_enabled 1")
        Thread.sleep(500)
        return accessibilityOn(c)
    }

    // ---------- utilidades ----------

    fun label(c: Context, pkg: String): String = try {
        val pm = c.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    fun homePackage(c: Context): String? = try {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        c.packageManager.resolveActivity(i, 0)?.activityInfo?.packageName
    } catch (_: Exception) {
        null
    }

    fun imePackage(c: Context): String? =
        Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')

    fun log(c: Context, msg: String) {
        synchronized(this) {
            val time = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date())
            val lines = (listOf("$time  $msg") + logLines(c)).take(60)
            prefs(c).edit().putString(K_LOG, lines.joinToString("\n")).apply()
        }
    }

    fun logLines(c: Context): List<String> =
        prefs(c).getString(K_LOG, "")!!.split("\n").filter { it.isNotBlank() }
}

/** Nome desta app, sem depender do BuildConfig. */
object BuildConfigPkg {
    const val SELF = "pt.ricardo.poupabateria"
}
