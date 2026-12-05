package com.ccapibara.rpsync.probe

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class UiState(
    val host: String = "",
    val port: String = "8080",
    val bindWifi: Boolean = true,
    val load: Boolean = true,
    val redact: Boolean = true,
    val maxConcurrency: String = "8",
    val requestsPerStep: String = "24",
    val running: String? = null,       // nom de l'action en cours
    val lastRun: File? = null,
    val log: List<String> = emptyList(),
)

class ProbeViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("probe", Context.MODE_PRIVATE)
    private val cm = app.getSystemService(ConnectivityManager::class.java)
    private val _s = MutableStateFlow(
        UiState(host = prefs.getString("host", "") ?: "", port = prefs.getString("port", "8080") ?: "8080")
    )
    val state = _s.asStateFlow()

    private var job: Job? = null
    private var wifi: NetworkHandle? = null
    private var engine: ProbeEngine? = null
    private val netNotes = mutableListOf<String>()

    fun edit(f: (UiState) -> UiState) = _s.update(f)

    private fun log(msg: String) = _s.update { it.copy(log = (it.log + msg).takeLast(2000)) }

    private fun launchAction(name: String, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        _s.update { it.copy(running = name) }
        job = viewModelScope.launch {
            try { block() } catch (e: kotlinx.coroutines.CancellationException) { log("— annulé —"); throw e }
            catch (e: Exception) { log("ERREUR : ${e.javaClass.simpleName}: ${e.message}") }
            finally { _s.update { it.copy(running = null) } }
        }
    }

    fun cancel() { job?.cancel() }

    private suspend fun ensureWifi(): NetworkHandle? {
        wifi?.let { return it }
        log("Demande du réseau Wi-Fi (sans exigence d'Internet)…")
        val h = requestNetwork(cm, NetworkCapabilities.TRANSPORT_WIFI, internet = false)
        if (h == null) log("  aucun réseau Wi-Fi obtenu en 10 s — êtes-vous connecté au Wi-Fi du boîtier ?")
        else { log("  Wi-Fi : ${h.describe()}"); netNotes += "Wi-Fi : ${h.describe()}" }
        wifi = h; return h
    }

    fun detect() = launchAction("Détection") {
        val h = ensureWifi() ?: return@launchAction
        val gw = h.gateway()
        log("Passerelle = $gw (en mode point d'accès, c'est le boîtier)")
        val old = _s.value.host
        if (gw != null && gw != old) { _s.update { it.copy(host = gw) }; log("IP du boîtier : $old → $gw") }
        val host = _s.value.host.ifBlank { return@launchAction }
        val c = cameraClient(h.network, host)
        val r = withContext(Dispatchers.IO) {
            runCatching { c.newCall(Request.Builder().url(baseUrl()).build()).execute().use { it.code } }
        }
        log("GET ${baseUrl()} → ${r.getOrElse { "échec : ${it.javaClass.simpleName} ${it.message}" }}")
    }

    private fun baseUrl(): HttpUrl = HttpUrl.Builder().scheme("http").host(_s.value.host.trim())
        .port(_s.value.port.toIntOrNull() ?: 8080).addPathSegment("ccapi").build()

    private fun newEngine(): ProbeEngine {
        val st = _s.value
        prefs.edit().putString("host", st.host.trim()).putString("port", st.port.trim()).apply()
        val net = if (st.bindWifi) wifi?.network else null
        val base = HttpUrl.Builder().scheme("http").host(st.host.trim()).port(st.port.toIntOrNull() ?: 8080).build()
        val dir = File(getApplication<Application>().getExternalFilesDir(null), "runs/" +
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())).apply { mkdirs() }
        _s.update { it.copy(lastRun = dir) }
        log("Résultats : ${dir.absolutePath}")
        return ProbeEngine(
            cameraClient(net, st.host.trim()), base, dir,
            ProbeEngine.Config(
                redact = st.redact, load = st.load,
                maxConcurrency = st.maxConcurrency.toIntOrNull()?.coerceIn(1, 16) ?: 8,
                requestsPerStep = st.requestsPerStep.toIntOrNull()?.coerceIn(4, 200) ?: 24,
            ),
        ) { log(it) }.also { engine = it }
    }

    private fun extraNotes() = listOf(
        "Téléphone : ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        "Binding Wi-Fi (socketFactory) : ${_s.value.bindWifi}",
    ) + netNotes

    fun runProbe() = launchAction("Sonde") {
        if (_s.value.host.isBlank()) { log("Renseignez l'IP du boîtier (ou « Détecter »)"); return@launchAction }
        if (_s.value.bindWifi) ensureWifi()
        val e = newEngine()
        try { e.runAll() } finally {
            withContext(Dispatchers.IO) { e.writeReport(extraNotes()) }
            log("Rapport écrit : ccapi-benchmarks.md — utilisez « Partager »")
        }
    }

    fun eventTest() = launchAction("Événements") {
        if (_s.value.host.isBlank()) { log("Renseignez l'IP du boîtier"); return@launchAction }
        if (_s.value.bindWifi) ensureWifi()
        val e = engine ?: newEngine().also { withContext(Dispatchers.IO) { it.discovery() } }
        try { withContext(Dispatchers.IO) { e.eventPolling(liveSeconds = 30) } }
        finally { withContext(Dispatchers.IO) { e.writeReport(extraNotes()) } }
    }

    /** Scan TCP de ports courants sur le boîtier (via le réseau Wi-Fi) : ouvert / refusé / délai. */
    fun portScan() = launchAction("Ports") {
        val host = _s.value.host.ifBlank { log("Renseignez l'IP"); return@launchAction }
        val h = ensureWifi()
        val ports = listOf(80, 443, 8080, 8443, 8000, 8008, 8888, 49152, 15740, 5000, 5353, 1900, 9000)
        val lines = mutableListOf("Scan TCP de $host :")
        log(lines[0])
        for (port in ports) {
            val t0 = System.nanoTime()
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val sock = h?.network?.socketFactory?.createSocket() ?: java.net.Socket()
                    sock.use { it.connect(java.net.InetSocketAddress(host, port), 1500) }; "OUVERT"
                }.getOrElse { e -> when (e) { is java.net.ConnectException -> "refusé"; is java.net.SocketTimeoutException -> "délai"; else -> e.javaClass.simpleName } }
            }
            val l = "  $port → $res (${"%.0f".format((System.nanoTime() - t0) / 1e6)} ms)"; log(l); lines += l
        }
        _s.value.lastRun?.let { File(it, "ports.txt").appendText(lines.joinToString("\n", postfix = "\n")) }
    }

    /** Vérifie qu'on joint Internet par le cellulaire PENDANT que le Wi-Fi du boîtier est actif. */
    fun dualNetworkTest() = launchAction("Double réseau") {
        val target = "https://www.infomaniak.com/"
        val lines = mutableListOf<String>()
        fun note(s: String) { log(s); lines += s }
        val w = ensureWifi()
        note("Cellulaire : demande TRANSPORT_CELLULAR + INTERNET…")
        val cell = requestNetwork(cm, NetworkCapabilities.TRANSPORT_CELLULAR, internet = true)
        note("  cellulaire : ${cell?.describe() ?: "non obtenu en 10 s (données mobiles coupées ?)"}")
        for ((label, net) in listOf("cellulaire" to cell?.network, "wifi-boîtier" to w?.network, "réseau par défaut" to null)) {
            if (label != "réseau par défaut" && net == null) continue
            val t0 = System.nanoTime()
            val r = withContext(Dispatchers.IO) {
                runCatching { internetClient(net).newCall(Request.Builder().url(target).head().build()).execute().use { it.code.toString() } }
            }
            note("  HEAD $target via $label → ${r.getOrElse { "échec : ${it.javaClass.simpleName}" }} " +
                "(${"%.0f".format((System.nanoTime() - t0) / 1e6)} ms)")
        }
        cell?.release()
        _s.value.lastRun?.let { File(it, "dual-network.txt").appendText(lines.joinToString("\n", postfix = "\n")) }
        netNotes += lines
    }

    /** Zippe le dernier dossier de résultats dans le cache pour partage via FileProvider. */
    suspend fun zipLastRun(): File? = withContext(Dispatchers.IO) {
        val dir = _s.value.lastRun ?: return@withContext null
        val out = File(getApplication<Application>().cacheDir, "share").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val zip = File(out, "ccapi-probe-${dir.name}.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                z.putNextEntry(ZipEntry(f.relativeTo(dir).path)); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
        }
        zip
    }

    override fun onCleared() { wifi?.release() }
}
