package pt.ricardo.poupabateria

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.util.Locale

private val Green = Color(0xFF7BE495)
private val Moon = Color(0xFFFFD166)
private val Red = Color(0xFFFF7A7A)
private val Blue = Color(0xFF7FB2FF)
private val PT = Locale("pt", "PT")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Green,
                    onPrimary = Color(0xFF0E2A18),
                    secondaryContainer = Color(0xFF26352B),
                    onSecondaryContainer = Green,
                    background = Color(0xFF121416),
                    surface = Color(0xFF121416),
                    surfaceContainer = Color(0xFF1B1E21),
                    surfaceVariant = Color(0xFF22262A),
                )
            ) { App() }
        }
    }
}

private data class Status(
    val shizukuInstalled: Boolean,
    val shizukuRunning: Boolean,
    val shizukuGranted: Boolean,
    val accessibility: Boolean,
) {
    val ready get() = shizukuRunning && shizukuGranted && accessibility

    companion object {
        fun read(c: Context) = Status(
            shizukuInstalled = runCatching { c.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0); true }.getOrDefault(false),
            shizukuRunning = Shell.running(),
            shizukuGranted = Shell.granted(),
            accessibility = Sleeper.accessibilityOn(c),
        )
    }
}

private val iconCache = HashMap<String, ImageBitmap?>()

private fun appIcon(c: Context, pkg: String): ImageBitmap? = synchronized(iconCache) {
    iconCache.getOrPut(pkg) {
        runCatching { c.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()
    }
}

private fun isSystemApp(c: Context, pkg: String) = runCatching {
    (c.packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM) != 0
}.getOrDefault(false)

private fun f1(v: Double) = String.format(PT, "%.1f", v)

@Composable
private fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var status by remember { mutableStateOf(Status.read(ctx)) }
    var version by remember { mutableIntStateOf(0) }   // muda sempre que a lista/estado muda
    var report by remember { mutableStateOf<BatteryReport.Report?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        status = Status.read(ctx)
        version++
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
    DisposableEffect(Unit) {
        val got = Shizuku.OnBinderReceivedListener { refresh() }
        val dead = Shizuku.OnBinderDeadListener { refresh() }
        val perm = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }
        Shizuku.addBinderReceivedListenerSticky(got)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(perm)
        onDispose {
            Shizuku.removeBinderReceivedListener(got)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeRequestPermissionResultListener(perm)
        }
    }

    fun analyse() {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { BatteryReport.read(ctx) } }
            loading = false
            r.onSuccess {
                report = it
                if (it.rows.isEmpty()) error = "O Android não devolveu dados de bateria (${it.raw} linhas lidas)."
            }.onFailure { error = it.message }
        }
    }

    /** Adormecer a partir da lista de gasto. */
    fun sleepApp(pkg: String) {
        scope.launch {
            val msg = withContext(Dispatchers.IO) {
                Sleeper.manage(ctx, pkg)
                if (Sleeper.busyReason(ctx, pkg) != null) {
                    WatchService.instance?.schedule(pkg, 60_000)
                    "${Sleeper.label(ctx, pkg)} está a tocar — adormece quando parar."
                } else if (Sleeper.sleep(ctx, pkg, "pediste")) {
                    "${Sleeper.label(ctx, pkg)} está a dormir até a abrires."
                } else "Não consegui — o Shizuku está ligado?"
            }
            notice = msg
            refresh()
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                NavItem(tab == 0, Icons.Rounded.BarChart, "Gasto") { tab = 0 }
                NavItem(tab == 1, Icons.Rounded.Bedtime, "A dormir") { tab = 1 }
                NavItem(tab == 2, Icons.Rounded.Settings, "Definições") { tab = 2 }
            }
        }
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .padding(horizontal = 14.dp)
        ) {
            Spacer(Modifier.height(10.dp))
            Text("Poupa Bateria", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            SetupCard(status, onChanged = { refresh() })
            notice?.let {
                Text(
                    it, color = Moon, fontSize = 13.sp,
                    modifier = Modifier
                        .padding(vertical = 4.dp)
                        .clickable { notice = null }
                )
            }
            when (tab) {
                0 -> UsageTab(status, report, loading, error, version, ::analyse, ::sleepApp)
                1 -> SleepingTab(status, version, onChanged = { refresh() })
                else -> SettingsTab(version, onChanged = { refresh() })
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.NavItem(
    selected: Boolean, icon: ImageVector, label: String, onClick: () -> Unit
) {
    NavigationBarItem(
        selected = selected, onClick = onClick,
        icon = { Icon(icon, null) }, label = { Text(label) }
    )
}

// ---------------------------------------------------------------- preparação

@Composable
private fun SetupCard(s: Status, onChanged: () -> Unit) {
    if (s.ready) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF2B2318)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Warning, null, tint = Moon, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Falta preparar", fontWeight = FontWeight.SemiBold, color = Moon)
            }
            Spacer(Modifier.height(6.dp))
            when {
                !s.shizukuInstalled -> {
                    Text("1. Instala o Shizuku (gratuito). É ele que deixa esta app parar outras apps sem root.", fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=moe.shizuku.privileged.api")))
                    }) { Text("Instalar Shizuku") }
                }
                !s.shizukuRunning -> {
                    Text(
                        "2. Abre o Shizuku e carrega em \"Iniciar\" (por depuração sem fios). " +
                            "Depois de reiniciares o telemóvel tens de voltar a fazer isto.", fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = {
                        ctx.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")?.let { ctx.startActivity(it) }
                    }) { Text("Abrir Shizuku") }
                }
                !s.shizukuGranted -> {
                    Text("3. Dá permissão a esta app no Shizuku.", fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { runCatching { Shizuku.requestPermission(1) } }) { Text("Dar permissão") }
                }
                !s.accessibility -> {
                    Text(
                        "4. Liga a vigilância: é ela que vê quando abres uma app adormecida (só o nome da app, " +
                            "nada do que está no ecrã) para a acordar, e a volta a adormecer quando sais.", fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = !busy, onClick = {
                            busy = true
                            scope.launch {
                                withContext(Dispatchers.IO) { Sleeper.enableAccessibility(ctx) }
                                busy = false
                                onChanged()
                            }
                        }) { Text("Ligar vigilância") }
                        OutlinedButton(onClick = {
                            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }) { Text("Abrir definições") }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- gasto

@Composable
private fun UsageTab(
    s: Status,
    report: BatteryReport.Report?,
    loading: Boolean,
    error: String?,
    version: Int,
    onAnalyse: () -> Unit,
    onSleep: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val managed = remember(version) { Sleeper.managed(ctx) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Gasto desde a última carga", fontWeight = FontWeight.SemiBold)
            report?.capacity?.let {
                Text("Bateria de ${it.toInt()} mAh", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        FilledTonalButton(
            enabled = s.shizukuRunning && s.shizukuGranted && !loading,
            onClick = onAnalyse,
            contentPadding = PaddingValues(horizontal = 12.dp)
        ) {
            Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text(if (report == null) "Analisar" else "Atualizar")
        }
    }
    Spacer(Modifier.height(6.dp))
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { Text(it, color = Red, fontSize = 13.sp) }
    if (report == null && !loading) {
        Text(
            "Carrega em Analisar para ver que apps estão a gastar mais. A barra verde-clara é o gasto em segundo plano " +
                "(sem estares a usar a app) — é esse que esta app corta.",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    val rows = report?.rows.orEmpty()
    val max = rows.maxOfOrNull { it.mah } ?: 1.0
    LazyColumn(Modifier.fillMaxSize()) {
        items(rows.take(60), key = { it.uid }) { r ->
            UsageRow(r, max, r.pkg != null && r.pkg in managed, onSleep)
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        }
    }
}

@Composable
private fun UsageRow(r: BatteryReport.Row, max: Double, managed: Boolean, onSleep: (String) -> Unit) {
    val ctx = LocalContext.current
    val canSleep = r.pkg != null && r.uid >= 10000 && !Sleeper.isProtected(ctx, r.pkg)
    Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        AppIcon(r.pkg)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(r.label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
            val parts = buildList {
                add("${f1(r.mah)} mAh")
                r.percent?.let { add("${f1(it)}%") }
                r.background?.let { add("fundo ${f1(it)} mAh") }
            }
            Text(parts.joinToString(" · "), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(3.dp))
            UsageBar(r.mah / max, (r.background ?: 0.0) / max)
        }
        Spacer(Modifier.width(8.dp))
        when {
            managed -> Icon(Icons.Rounded.Bedtime, "Gerida", tint = Moon, modifier = Modifier.size(22.dp))
            canSleep -> OutlinedButton(
                onClick = { onSleep(r.pkg!!) },
                contentPadding = PaddingValues(horizontal = 10.dp),
                modifier = Modifier.height(32.dp)
            ) { Text("Adormecer", fontSize = 12.sp) }
            else -> Spacer(Modifier.width(22.dp))
        }
    }
}

@Composable
private fun UsageBar(total: Double, background: Double) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Box(
            Modifier
                .fillMaxWidth(total.toFloat().coerceIn(0.01f, 1f))
                .height(5.dp)
                .background(Blue.copy(alpha = 0.55f))
        )
        if (background > 0) Box(
            Modifier
                .fillMaxWidth(background.toFloat().coerceIn(0.01f, 1f))
                .height(5.dp)
                .background(Green)
        )
    }
}

@Composable
private fun AppIcon(pkg: String?) {
    val ctx = LocalContext.current
    val img = remember(pkg) { pkg?.let { appIcon(ctx, it) } }
    if (img != null) {
        Image(img, null, Modifier.size(34.dp))
    } else {
        Box(
            Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        )
    }
}

// ---------------------------------------------------------------- a dormir

@Composable
private fun SleepingTab(s: Status, version: Int, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val managed = remember(version) { Sleeper.managed(ctx).sortedBy { Sleeper.label(ctx, it).lowercase() } }
    val sleeping = remember(version) { Sleeper.sleeping(ctx) }
    val car = remember(version) { Sleeper.carApps(ctx) }
    var busy by remember { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Apps geridas (${managed.size})", fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        if (managed.isNotEmpty()) FilledTonalButton(
            enabled = s.shizukuGranted && !busy,
            contentPadding = PaddingValues(horizontal = 12.dp),
            onClick = {
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) {
                        for (p in managed) {
                            if (Sleeper.carFree(ctx, p) || Sleeper.busyReason(ctx, p) != null) {
                                WatchService.instance?.schedule(p, 60_000)
                            } else Sleeper.sleep(ctx, p, "adormecer todas")
                        }
                    }
                    busy = false
                    onChanged()
                }
            }
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Icon(Icons.Rounded.Bedtime, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Adormecer todas")
        }
    }
    Spacer(Modifier.height(4.dp))
    if (managed.isEmpty()) {
        Text(
            "Ainda não há apps a dormir. Vai a Gasto, carrega em Analisar e escolhe as que queres adormecer.",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    Text(
        "Ficam paradas e sem segundo plano até as abrires. Quando sais, voltam a dormir passados " +
            "${Sleeper.graceMinutes(ctx)} min — mas nunca enquanto estiverem a tocar música.",
        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Spacer(Modifier.height(4.dp))
    LazyColumn(Modifier.fillMaxSize()) {
        items(managed, key = { it }) { pkg ->
            val asleep = pkg in sleeping
            val inCar = pkg in car
            Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(pkg)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(Sleeper.label(ctx, pkg), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                    Text(
                        if (asleep) "A dormir" else "Livre (aberta há pouco ou a tocar)",
                        fontSize = 12.sp, color = if (asleep) Moon else Green
                    )
                }
                // Livre no carro
                IconButton(
                    onClick = {
                        Sleeper.setCarApp(ctx, pkg, !inCar)
                        onChanged()
                    },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = if (inCar) Blue.copy(alpha = 0.22f) else Color.Transparent,
                        contentColor = if (inCar) Blue else MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier.size(36.dp)
                ) { Icon(Icons.Rounded.DirectionsCar, "Livre no carro", modifier = Modifier.size(20.dp)) }
                Spacer(Modifier.width(4.dp))
                // Tirar da lista
                IconButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { Sleeper.unmanage(ctx, pkg) }
                            onChanged()
                        }
                    },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Red.copy(alpha = 0.15f), contentColor = Red
                    ),
                    modifier = Modifier.size(36.dp)
                ) { Icon(Icons.Rounded.Close, "Tirar", modifier = Modifier.size(20.dp)) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
        }
        item {
            Spacer(Modifier.height(8.dp))
            Text(
                "🚗 azul = fica livre no carro e com auscultadores Bluetooth ligados (ver Definições). " +
                    "✕ = tira da lista e a app volta ao normal.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ---------------------------------------------------------------- definições

@SuppressLint("MissingPermission")
@Composable
private fun SettingsTab(version: Int, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val grace = remember(version) { Sleeper.graceMinutes(ctx) }
    val carName = remember(version) { Sleeper.carDeviceName(ctx) }
    val log = remember(version) { Sleeper.logLines(ctx) }
    val autoplay = remember(version) { Sleeper.carAutoplay(ctx) }
    val headphones = remember(version) { Sleeper.headphonesFree(ctx) }
    var pick by remember { mutableStateOf(false) }
    var pickAuto by remember { mutableStateOf(false) }

    val btPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pick = true
    }
    fun hasBt() = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text("Tempo até voltar a dormir", fontWeight = FontWeight.SemiBold)
            Text(
                "Depois de saíres de uma app (ou desligares o ecrã) e ela não estiver a tocar.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { Sleeper.setGraceMinutes(ctx, grace - 1); onChanged() }) {
                    Icon(Icons.Rounded.Remove, "Menos")
                }
                Text("$grace min", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = { Sleeper.setGraceMinutes(ctx, grace + 1); onChanged() }) {
                    Icon(Icons.Rounded.Add, "Mais")
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.surfaceVariant)

            Text("Carro", fontWeight = FontWeight.SemiBold)
            Text(
                "Quando o telemóvel liga por Bluetooth a este aparelho, as apps marcadas com 🚗 ficam livres " +
                    "e a app escolhida abre e começa a tocar sozinha.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.DirectionsCar, null, tint = Blue, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(carName ?: "Nenhum escolhido", modifier = Modifier.weight(1f))
                OutlinedButton(onClick = {
                    if (hasBt()) pick = true else btPerm.launch(Manifest.permission.BLUETOOTH_CONNECT)
                }) { Text("Escolher") }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.PlayArrow, null, tint = Green, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text("Pôr a tocar ao ligar", fontSize = 14.sp)
                    Text(
                        autoplay?.let { Sleeper.label(ctx, it) } ?: "Nada",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = { pickAuto = true }) { Text("Mudar") }
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Headphones, null, tint = Blue, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text("Também livres com auscultadores", fontSize = 14.sp)
                    Text(
                        "As apps 🚗 não adormecem enquanto houver auscultadores ou coluna Bluetooth ligados, " +
                            "para o toque de play continuar a funcionar.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = headphones, onCheckedChange = { Sleeper.setHeadphonesFree(ctx, it); onChanged() })
            }
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = {
                val svc = WatchService.instance
                if (svc == null) Toast.makeText(ctx, "A vigilância está desligada", Toast.LENGTH_SHORT).show()
                else {
                    svc.testCar()
                    Toast.makeText(ctx, "A abrir e pôr a tocar… vê o Registo daqui a 15 s", Toast.LENGTH_LONG).show()
                }
            }) { Text("Testar agora (como se ligasses ao carro)") }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.surfaceVariant)

            Text("Registo", fontWeight = FontWeight.SemiBold)
            if (log.isEmpty()) Text("Ainda nada.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(log) {
            Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 1.dp))
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    if (pickAuto) {
        val choices = remember {
            (Sleeper.carApps(ctx) + Sleeper.managed(ctx) + listOfNotNull(Sleeper.carAutoplay(ctx)))
                .distinct().sortedBy { Sleeper.label(ctx, it).lowercase() }
        }
        AlertDialog(
            onDismissRequest = { pickAuto = false },
            title = { Text("Que app pôr a tocar?") },
            text = {
                LazyColumn {
                    item {
                        Text("Nada", modifier = Modifier
                            .fillMaxWidth()
                            .clickable { Sleeper.setCarAutoplay(ctx, null); pickAuto = false; onChanged() }
                            .padding(vertical = 10.dp))
                    }
                    items(choices) { p ->
                        Text(Sleeper.label(ctx, p), modifier = Modifier
                            .fillMaxWidth()
                            .clickable { Sleeper.setCarAutoplay(ctx, p); pickAuto = false; onChanged() }
                            .padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickAuto = false }) { Text("Cancelar") } }
        )
    }

    if (pick) {
        val devices = remember {
            runCatching {
                (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bondedDevices
                    ?.map { (it.name ?: it.address) to it.address }?.sortedBy { it.first.lowercase() }
            }.getOrNull().orEmpty()
        }
        AlertDialog(
            onDismissRequest = { pick = false },
            title = { Text("Qual é o carro?") },
            text = {
                LazyColumn {
                    if (devices.isEmpty()) item { Text("Não há aparelhos Bluetooth emparelhados (ou o Bluetooth está desligado).") }
                    items(devices) { (name, addr) ->
                        Text(
                            name,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    Sleeper.setCarDevice(ctx, addr, name)
                                    pick = false
                                    onChanged()
                                }
                                .padding(vertical = 10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    Sleeper.setCarDevice(ctx, null, null)
                    Sleeper.setCarConnected(ctx, false)
                    pick = false
                    onChanged()
                }) { Text("Nenhum") }
            },
            dismissButton = { TextButton(onClick = { pick = false }) { Text("Cancelar") } }
        )
    }
}
