package pt.ricardo.poupabateria

import android.content.Context

/** Gasto de bateria por app desde a última carga, lido das estatísticas do próprio Android. */
object BatteryReport {

    data class Row(
        val uid: Int,
        val pkg: String?,          // null = parte do sistema
        val label: String,
        val mah: Double,
        val background: Double?,   // segundo plano + serviço em 1.º plano + em cache (se o Android der)
        val foreground: Double?,
        val percent: Double?,      // % da capacidade da bateria
    )

    data class Report(val rows: List<Row>, val capacity: Double?, val raw: Int)

    private val uidLine = Regex("""^\s*UID (u\d+a\d+|\d+): ([\d.,]+)(.*)$""", RegexOption.IGNORE_CASE)
    private val stateRe = Regex("""\b(fgs|fg|bg|cached): ([\d.,]+)""")
    private val capRe = Regex("""Capacity: ([\d.,]+)""")

    private fun num(s: String) = s.replace(',', '.').toDoubleOrNull()

    private fun parseUid(s: String): Int? {
        val m = Regex("""u(\d+)a(\d+)""").matchEntire(s)
        if (m != null) {
            val user = m.groupValues[1].toInt()
            return user * 100000 + 10000 + m.groupValues[2].toInt()
        }
        return s.toIntOrNull()
    }

    fun read(c: Context): Report {
        var out = Shell.run("dumpsys batterystats --usage", 60).out
        if (!out.lineSequence().any { uidLine.containsMatchIn(it) }) {
            out = Shell.run("dumpsys batterystats", 90).out
        }
        val capacity = capRe.find(out)?.groupValues?.get(1)?.let(::num)

        val byUid = LinkedHashMap<Int, Triple<Double, Double?, Double?>>()
        for (line in out.lineSequence()) {
            val m = uidLine.find(line) ?: continue
            val uid = parseUid(m.groupValues[1]) ?: continue
            if (uid in byUid) continue // fica a primeira (o total desde a última carga)
            val total = num(m.groupValues[2]) ?: continue
            var fg: Double? = null
            var bg: Double? = null
            for (s in stateRe.findAll(m.groupValues[3])) {
                val v = num(s.groupValues[2]) ?: continue
                when (s.groupValues[1]) {
                    "fg" -> fg = v
                    else -> bg = (bg ?: 0.0) + v
                }
            }
            byUid[uid] = Triple(total, fg, bg)
        }

        val pm = c.packageManager
        val rows = byUid.mapNotNull { (uid, v) ->
            if (v.first < 0.05) return@mapNotNull null
            if (uid >= 100000) return@mapNotNull null // outros perfis (ex.: trabalho)
            val pkgs = if (uid >= 10000) runCatching { pm.getPackagesForUid(uid)?.toList() }.getOrNull().orEmpty() else emptyList()
            val pkg = pkgs.firstOrNull()
            val label = when {
                pkg != null -> Sleeper.label(c, pkg) + if (pkgs.size > 1) " (+${pkgs.size - 1})" else ""
                else -> systemName(uid)
            }
            Row(
                uid = uid,
                pkg = if (pkgs.size == 1) pkg else null,
                label = label,
                mah = v.first,
                background = v.third,
                foreground = v.second,
                percent = capacity?.takeIf { it > 0 }?.let { v.first / it * 100 },
            )
        }.sortedByDescending { it.mah }

        return Report(rows, capacity, byUid.size)
    }

    private fun systemName(uid: Int) = when (uid) {
        0 -> "Sistema (núcleo)"
        1000 -> "Sistema Android"
        1001 -> "Rede móvel"
        1002 -> "Bluetooth"
        1010 -> "Wi-Fi"
        1013 -> "Multimédia"
        1041 -> "Áudio"
        1047 -> "Câmara"
        2000 -> "Shizuku / shell"
        else -> "Sistema ($uid)"
    }
}
