package pt.ricardo.poupabateria

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

/**
 * Corre comandos de sistema (como o "adb shell") através do Shizuku.
 * É isto que deixa parar outras apps e ler as estatísticas da bateria sem root.
 */
object Shell {

    data class Result(val code: Int, val out: String, val err: String) {
        val ok get() = code == 0
    }

    // Na API 13 do Shizuku o newProcess deixou de ser público; continua a funcionar por reflexão.
    private val newProcess: Method by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }
    }

    fun running(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun granted(): Boolean = try {
        running() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    /** Espera um pouco pelo Shizuku (útil logo depois de a app arrancar). */
    fun waitReady(maxMs: Long = 4000): Boolean {
        val end = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < end) {
            if (granted()) return true
            Thread.sleep(250)
        }
        return granted()
    }

    fun run(cmd: String, timeoutSec: Long = 30): Result {
        if (!granted()) return Result(-1, "", "Shizuku não está ligado")
        return try {
            val p = newProcess.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
            var err = ""
            val errThread = Thread { err = runCatching { p.errorStream.bufferedReader().readText() }.getOrDefault("") }
            errThread.start()
            val out = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) p.destroy()
            errThread.join(2000)
            Result(runCatching { p.exitValue() }.getOrDefault(-1), out, err)
        } catch (t: Throwable) {
            Result(-1, "", t.cause?.message ?: t.message ?: t.toString())
        }
    }

    private val pkgRegex = Regex("^[A-Za-z0-9_.]+$")

    /** Evita que um nome estranho entre num comando. */
    fun safePkg(pkg: String) = pkgRegex.matches(pkg)
}
