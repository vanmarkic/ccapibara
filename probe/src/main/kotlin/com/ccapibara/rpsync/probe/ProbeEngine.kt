package com.ccapibara.rpsync.probe

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * Sonde CCAPI en lecture seule — portage Kotlin de tools/ccapi-probe.sh.
 *
 * Seul `GET /ccapi` est codé en dur. Tous les autres chemins sont extraits des réponses.
 * Les paramètres `?kind=info|thumbnail|display`, `?kind=number`, `?page=N`, `?timeout=immediately`
 * sont des HYPOTHÈSES : chacun est essayé et son code HTTP enregistré.
 *
 * Différence avec le script : OkHttp réutilise les connexions (keep-alive), comme le fera l'app.
 */
class ProbeEngine(
    private val client: OkHttpClient,
    private val base: HttpUrl,
    private val outDir: File,
    private val config: Config = Config(),
    private val log: (String) -> Unit,
) {
    data class Config(
        val redact: Boolean = true,
        val load: Boolean = true,
        val maxConcurrency: Int = 8,
        val requestsPerStep: Int = 24,
        val maxDirs: Int = 300,
        val pauseBetweenStepsMs: Long = 2000,
        val recoveryTimeoutS: Int = 90,
    )

    data class Res(
        val path: String, val status: Int, val totalMs: Double, val headersMs: Double,
        val bytes: Long, val contentType: String, val error: String? = null,
        val body: ByteArray? = null,
    ) { val ok get() = status == 200 }

    data class Step(
        val label: String, val concurrency: Int, val wallS: Double, val n: Int, val ok: Int, val err: Int,
        val p50: Double, val p95: Double, val max: Double, val bytes: Long, val codes: String,
    ) {
        val reqPerS get() = if (wallS > 0) ok / wallS else 0.0
        val mbPerS get() = if (wallS > 0) bytes / wallS / 1_048_576 else 0.0
    }

    private val samples = File(outDir, "ccapi-samples").apply { mkdirs() }
    private val jsonDir = File(samples, "json").apply { mkdirs() }
    private val headersDir = File(samples, "headers").apply { mkdirs() }
    private val binDir = File(samples, "binary").apply { mkdirs() }
    private val logFile = File(samples, "probe-log.tsv").apply {
        writeText("ts\tmethod\tstatus\ttotal_ms\theaders_ms\tbytes\tcontent_type\terror\tpath\n")
    }
    private val json = Json { prettyPrint = true }

    // Résultats du rapport
    val allPaths = sortedSetOf<String>()
    val simpleGets = mutableListOf<Res>()
    val listing = mutableListOf<List<String>>()        // dir, http, http kind=number, pages, files, s
    val files = sortedSetOf<String>()
    val variants = mutableListOf<Pair<String, Res>>()  // ext/kind → res
    val sequential = mutableListOf<Pair<String, Res>>()
    val ramps = mutableListOf<Step>()
    val recoveries = mutableListOf<Triple<String, Int, String>>()
    val events = mutableListOf<Res>()
    var model = "?"; var firmware = "?"
    var stillAliveAfterLoad: Boolean? = null

    // ---------------------------------------------------------------- HTTP

    private fun url(path: String): HttpUrl = (base.toString().trimEnd('/') + path).toHttpUrl()

    /** GET bloquant, mesuré. keepBody : conserve le corps en mémoire (JSON, vignettes). */
    fun get(path: String, keepBody: Boolean = true, callRef: AtomicReference<Call?>? = null): Res {
        val t0 = System.nanoTime()
        val res = try {
            val call = client.newCall(Request.Builder().url(url(path)).get().build())
            callRef?.set(call)
            call.execute().use { r ->
                val th = (System.nanoTime() - t0) / 1e6
                val headers = r.headers.joinToString("\n") { "${it.first}: ${it.second}" }
                File(headersDir, slug(path) + ".txt").writeText("HTTP ${r.code} ${r.message}\n$headers\n")
                val src = r.body.source()
                var body: ByteArray? = null
                val bytes: Long = if (keepBody) { body = src.readByteArray(); body.size.toLong() } else {
                    val buf = okio.Buffer(); var total = 0L
                    while (true) { val n = src.read(buf, 64 * 1024); if (n < 0) break; total += n; buf.clear() }
                    total
                }
                Res(path, r.code, (System.nanoTime() - t0) / 1e6, th, bytes, r.header("Content-Type") ?: "", null, body)
            }
        } catch (e: Exception) {
            Res(path, 0, (System.nanoTime() - t0) / 1e6, 0.0, 0, "", e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
        synchronized(logFile) {
            logFile.appendText(
                "${System.currentTimeMillis()}\tGET\t${res.status}\t${"%.1f".format(res.totalMs)}\t" +
                    "${"%.1f".format(res.headersMs)}\t${res.bytes}\t${res.contentType}\t${res.error ?: ""}\t$path\n"
            )
        }
        return res
    }

    private fun parse(res: Res): JsonElement? =
        res.body?.let { runCatching { Json.parseToJsonElement(it.decodeToString()) }.getOrNull() }

    private fun saveJson(res: Res, el: JsonElement?) {
        if (el != null) File(jsonDir, slug(res.path) + ".json")
            .writeText(json.encodeToString(JsonElement.serializer(), if (config.redact) redact(el) else el))
        else if (res.body != null && res.body.isNotEmpty()) File(binDir, slug(res.path)).writeBytes(res.body)
    }

    private fun getJson(path: String): Pair<Res, JsonElement?> {
        val r = get(path); val el = parse(r); saveJson(r, el); return r to el
    }

    private fun alive(): Boolean = get("/ccapi", keepBody = false).ok

    // ---------------------------------------------------------------- étapes

    suspend fun runAll() = withContext(Dispatchers.IO) {
        discovery() ?: return@withContext
        coroutineContext.ensureActive(); crawlContents()
        coroutineContext.ensureActive(); probeVariants()
        if (config.load && files.isNotEmpty()) {
            coroutineContext.ensureActive(); sequentialLatency()
            coroutineContext.ensureActive(); loadRamps()
        }
        coroutineContext.ensureActive(); eventPolling(liveSeconds = 0)
    }

    /** Étape 1-2 : GET /ccapi puis GET sur les endpoints simples annoncés. */
    fun discovery(): Unit? {
        log("1/7 Découverte : GET ${url("/ccapi")}")
        val (r, el) = getJson("/ccapi")
        if (!r.ok || el == null) { log("ÉCHEC : /ccapi → HTTP ${r.status} ${r.error ?: ""}"); return null }
        allPaths += extractPaths(el)
        log("  ${allPaths.size} chemins annoncés")
        val deny = Regex("liveview|polling|monitoring|scroll|stream|contents", RegexOption.IGNORE_CASE)
        val simple = allPaths.filterNot { deny.containsMatchIn(it) }
        log("2/7 GET sur ${simple.size} endpoints simples")
        for (p in simple) {
            val (res, e) = getJson(p); simpleGets += res
            log("  ${res.status} $p")
            if (p.contains("deviceinformation") && e != null) {
                model = findString(e, "productname") ?: findString(e, "modelname") ?: model
                firmware = findString(e, "firmwareversion") ?: firmware
            }
        }
        return Unit
    }

    /** Étape 3 : parcours récursif des contenus, guidé par les réponses. */
    suspend fun crawlContents() {
        val roots = allPaths.filter { it.trimEnd('/').endsWith("/contents") }
        if (roots.isEmpty()) { log("3/7 Aucun endpoint …/contents annoncé"); return }
        log("3/7 Parcours des contenus depuis $roots")
        val queue = ArrayDeque(roots); val visited = mutableSetOf<String>()
        while (queue.isNotEmpty() && visited.size < config.maxDirs) {
            coroutineContext.ensureActive()
            val dir = queue.removeFirst()
            if (dir.isBlank() || !visited.add(dir)) continue
            val t0 = System.nanoTime()
            val (r, el) = getJson(dir)
            val children = el?.let { extractPaths(it) }?.toMutableSet() ?: mutableSetOf()
            val (rn, eln) = getJson("$dir?kind=number")          // HYPOTHÈSE
            val pages = eln?.let { findInt(it, Regex("page", RegexOption.IGNORE_CASE)) }
            if (pages != null && pages > 1) for (pg in 1..pages) {   // HYPOTHÈSE ?page=N
                getJson("$dir?page=$pg").second?.let { children += extractPaths(it) }
            }
            val dt = (System.nanoTime() - t0) / 1e9
            var nf = 0; var nd = 0
            for (c in children) {
                if (c == dir) continue
                if (isMedia(c)) { files += c; nf++ }
                else if (c.startsWith(dir) || c.contains("contents")) { queue.addLast(c); nd++ }
            }
            listing += listOf(dir, "${r.status}", "${rn.status}", pages?.toString() ?: "", "$nf", "%.3f".format(dt))
            log("  ${r.status} $dir → $nf fichiers, $nd sous-dossiers, pages=${pages ?: "?"}, ${"%.2f".format(dt)} s")
        }
        File(samples, "file-index.txt").writeText(files.joinToString("\n", postfix = "\n"))
        log("  total : ${files.size} fichiers média")
    }

    /** Étape 4 : ?kind=info|thumbnail|display + original, un fichier par extension. */
    fun probeVariants() {
        log("4/7 Variantes ?kind=… (HYPOTHÈSE)")
        for (ext in listOf("JPG", "CR3", "MP4", "MOV", "HIF")) {
            val f = files.lastOrNull { it.endsWith(".$ext", ignoreCase = true) } ?: continue
            for (kind in listOf("info", "thumbnail", "display")) {
                val r = get("$f?kind=$kind"); saveJson(r, if (kind == "info") parse(r) else null)
                if (kind != "info" && r.ok && r.body != null) File(binDir, slug(r.path)).writeBytes(r.body)
                variants += "$ext/$kind" to r.copy(body = null)
                log("  $ext kind=$kind → ${r.status} ${r.bytes} o ${"%.0f".format(r.totalMs)} ms")
            }
            val o = get(f, keepBody = false); variants += "$ext/original" to o
            log("  $ext original → ${o.status} ${o.bytes} o ${"%.0f".format(o.totalMs)} ms")
        }
    }

    private fun pickFiles(n: Int) = files.filter { isMedia(it, still = true) }.takeLast(n)
    private fun biggestCandidate() =
        files.lastOrNull { it.endsWith(".CR3", true) } ?: files.lastOrNull { it.endsWith(".JPG", true) }

    /** Étape 5 : latence séquentielle + débit soutenu. */
    suspend fun sequentialLatency() {
        log("5/7 Latence séquentielle : 15 thumbnail, 10 display, 3 originaux")
        for (f in pickFiles(15)) { coroutineContext.ensureActive(); sequential += "thumbnail" to get("$f?kind=thumbnail", false) }
        for (f in pickFiles(10)) { coroutineContext.ensureActive(); sequential += "display" to get("$f?kind=display", false) }
        val originals = (files.filter { it.endsWith(".CR3", true) } + files.filter { it.endsWith(".JPG", true) }).takeLast(3)
        for (f in originals) { coroutineContext.ensureActive(); sequential += "original" to get(f, false) }
        for (k in listOf("thumbnail", "display", "original")) {
            val s = stats(k, 0, 0.0, sequential.filter { it.first == k }.map { it.second })
            log("  $k : p50=${"%.0f".format(s.p50)} ms p95=${"%.0f".format(s.p95)} ms, ${s.bytes / maxOf(1, s.ok)} o/req")
        }
    }

    /** Étape 6 : montée en charge 1..max, arrêt à la première erreur. */
    suspend fun loadRamps() {
        log("6/7 Montée en charge (keep-alive, ${config.requestsPerStep} req/palier, 1..${config.maxConcurrency})")
        if (!alive()) { log("  boîtier injoignable avant la montée en charge"); return }
        ramp("thumbnail", "thumbnail", bg = false)
        if (alive()) ramp("display", "display", bg = false)
        if (alive()) ramp("thumbnail+bg-original", "thumbnail", bg = true)
        if (alive()) ramp("original", null, bg = false)
        stillAliveAfterLoad = alive()
        log(if (stillAliveAfterLoad == true) "  boîtier toujours joignable" else "  ATTENTION : boîtier injoignable après les tests")
    }

    private suspend fun ramp(label: String, kind: String?, bg: Boolean) = coroutineScope {
        for (c in 1..config.maxConcurrency) {
            ensureActive()
            val urls = if (kind == null) pickFiles(200).take(c)
            else { val src = pickFiles(200); if (src.isEmpty()) emptyList() else List(config.requestsPerStep) { src[it % src.size] + "?kind=$kind" } }
            if (urls.isEmpty()) { log("  pas de fichiers pour $label"); return@coroutineScope }

            val bgOn = AtomicBoolean(bg); val bgCall = AtomicReference<Call?>()
            val bgJob = if (bg) biggestCandidate()?.let { f ->
                launch(Dispatchers.IO) { while (bgOn.get()) get(f, false, bgCall) }
            } else null
            if (bg) delay(1000)

            val results = Collections.synchronizedList(mutableListOf<Res>())
            val ch = Channel<String>(Channel.UNLIMITED); urls.forEach { ch.trySend(it) }; ch.close()
            val t0 = System.nanoTime()
            coroutineScope { repeat(c) { launch(Dispatchers.IO) { for (u in ch) results += get(u, false) } } }
            val wall = (System.nanoTime() - t0) / 1e9
            bgOn.set(false); bgCall.get()?.cancel(); bgJob?.join()

            val s = stats(label, c, wall, results); ramps += s
            log("  $label c=$c : ok=${s.ok} err=${s.err} p50=${"%.0f".format(s.p50)} ms p95=${"%.0f".format(s.p95)} ms " +
                "${"%.1f".format(s.reqPerS)} req/s ${"%.2f".format(s.mbPerS)} MB/s [${s.codes}]")
            if (s.err > 0) {
                log("  ERREURS à c=$c → arrêt, attente de récupération…")
                val rec = waitRecovery(); recoveries += Triple(label, c, rec); log("  récupération : $rec s")
                return@coroutineScope
            }
            delay(config.pauseBetweenStepsMs)
        }
    }

    private suspend fun waitRecovery(): String {
        val t0 = System.nanoTime()
        repeat(config.recoveryTimeoutS) {
            if (alive()) return "%.1f".format((System.nanoTime() - t0) / 1e9)
            delay(1000)
        }
        return "NO_RECOVERY_${config.recoveryTimeoutS}s"
    }

    /** Étape 7 : event polling (si annoncé). liveSeconds > 0 : boucle pendant que l'utilisateur déclenche. */
    suspend fun eventPolling(liveSeconds: Int) {
        val poll = allPaths.lastOrNull { it.contains("event/polling", true) }
        if (poll == null) { log("7/7 Aucun endpoint event/polling annoncé"); return }
        log("7/7 Event polling : $poll")
        if (liveSeconds == 0) {
            for (q in listOf("", "?timeout=immediately")) {             // HYPOTHÈSE
                val (r, _) = getJson(poll + q); events += r.copy(body = null)
                log("  ${q.ifEmpty { "<sans paramètre>" }} → ${r.status} en ${"%.0f".format(r.totalMs)} ms")
            }
        } else {
            log("  >>> DÉCLENCHEZ 2-3 PHOTOS dans les $liveSeconds s <<<")
            val end = System.currentTimeMillis() + liveSeconds * 1000L; var i = 0
            while (System.currentTimeMillis() < end) {
                coroutineContext.ensureActive(); i++
                val r = get(poll); events += r.copy(path = "live-$i", body = null)
                parse(r)?.let { File(jsonDir, "event_polling_live_$i.json").writeText(json.encodeToString(JsonElement.serializer(), it)) }
                log("  événement $i → ${r.status} (${"%.0f".format(r.totalMs)} ms, ${r.bytes} o)")
            }
        }
    }

    // ---------------------------------------------------------------- rapport

    fun writeReport(extra: List<String> = emptyList()): File {
        val sb = StringBuilder()
        fun row(vararg c: Any?) = sb.append("| ").append(c.joinToString(" | ") { it?.toString() ?: "" }).append(" |\n")
        sb.append("# Benchmarks CCAPI — mesures réelles\n\n")
        sb.append("- Date : ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))} — boîtier : `$base`\n")
        sb.append("- Source : app Android de sonde (OkHttp, **keep-alive** : connexions réutilisées).\n")
        sb.append("- Modèle annoncé : $model — firmware : $firmware\n")
        extra.forEach { sb.append("- ").append(it).append('\n') }
        sb.append("\n## Endpoints annoncés par GET /ccapi\n\n```\n").append(allPaths.joinToString("\n")).append("\n```\n")
        sb.append("\n## GET simples\n\n| HTTP | ms | octets | chemin |\n|---|---|---|---|\n")
        simpleGets.forEach { row(it.status, "%.0f".format(it.totalMs), it.bytes, it.path) }
        sb.append("\n## Listing des dossiers\n\n| dossier | HTTP | HTTP ?kind=number | pages | fichiers | durée (s) |\n|---|---|---|---|---|---|\n")
        listing.forEach { row(*it.toTypedArray()) }
        sb.append("\n## Variantes par fichier\n\n| ext/kind | HTTP | total (ms) | en-têtes (ms) | octets | content-type | erreur |\n|---|---|---|---|---|---|---|\n")
        variants.forEach { (k, r) -> row(k, r.status, "%.0f".format(r.totalMs), "%.0f".format(r.headersMs), r.bytes, r.contentType, r.error) }
        sb.append("\n## Latence séquentielle\n\n| kind | n | ok | err | p50 (ms) | p95 (ms) | max (ms) | octets moy. |\n|---|---|---|---|---|---|---|---|\n")
        for (k in listOf("thumbnail", "display", "original")) {
            val l = sequential.filter { it.first == k }.map { it.second }; if (l.isEmpty()) continue
            val s = stats(k, 0, 0.0, l)
            row(k, s.n, s.ok, s.err, "%.0f".format(s.p50), "%.0f".format(s.p95), "%.0f".format(s.max), s.bytes / maxOf(1, s.ok))
        }
        sb.append("\n## Montée en charge\n\n| test | concurrence | durée (s) | n | ok | err | p50 (ms) | p95 (ms) | max (ms) | req/s | MB/s | codes |\n|---|---|---|---|---|---|---|---|---|---|---|---|\n")
        ramps.forEach { row(it.label, it.concurrency, "%.2f".format(it.wallS), it.n, it.ok, it.err, "%.0f".format(it.p50), "%.0f".format(it.p95), "%.0f".format(it.max), "%.1f".format(it.reqPerS), "%.2f".format(it.mbPerS), it.codes) }
        sb.append("\n## Récupération après erreur\n\n| test | concurrence en erreur | retour à 200 sur /ccapi (s) |\n|---|---|---|\n")
        recoveries.forEach { row(it.first, it.second, it.third) }
        sb.append("\nBoîtier joignable après la charge : ${stillAliveAfterLoad ?: "non testé"}\n")
        sb.append("\n## Event polling\n\n| requête | HTTP | total (ms) | octets |\n|---|---|---|---|\n")
        events.forEach { row(it.path, it.status, "%.0f".format(it.totalMs), it.bytes) }
        sb.append("\n## Journal brut\n\n`ccapi-samples/probe-log.tsv`, en-têtes dans `ccapi-samples/headers/`.\n")
        return File(outDir, "ccapi-benchmarks.md").apply { writeText(sb.toString()) }
    }

    companion object {
        private val MEDIA = Regex("""\.(jpe?g|cr3|cr2|mp4|mov|hif|heic|wav)$""", RegexOption.IGNORE_CASE)
        private val STILL = Regex("""\.(jpe?g|cr3)$""", RegexOption.IGNORE_CASE)
        private val ABS = Regex("""^https?://[^/]+(/ccapi/.*)$""")
        private val SENSITIVE = Regex("serial|mac|guid|uuid|owner|copyright|author", RegexOption.IGNORE_CASE)

        fun isMedia(p: String, still: Boolean = false) = (if (still) STILL else MEDIA).containsMatchIn(p.substringBefore('?'))

        fun slug(p: String) = p.removePrefix("/").replace(Regex("[/?&=]"), "_").replace(Regex("[^A-Za-z0-9._-]"), "-").take(180)

        /** Tous les chemins /ccapi/... présents comme chaînes dans un JSON (relatifs ou absolus). */
        fun extractPaths(el: JsonElement): Set<String> {
            val out = mutableSetOf<String>()
            fun walk(e: JsonElement) {
                when (e) {
                    is JsonObject -> e.values.forEach(::walk)
                    is JsonArray -> e.forEach(::walk)
                    is JsonPrimitive -> if (e.isString) {
                        val s = e.content
                        if (s.startsWith("/ccapi/")) out += s else ABS.find(s)?.let { out += it.groupValues[1] }
                    }
                }
            }
            walk(el); return out
        }

        fun redact(el: JsonElement): JsonElement = when (el) {
            is JsonObject -> JsonObject(el.mapValues { (k, v) ->
                if (SENSITIVE.containsMatchIn(k) && v is JsonPrimitive && v.isString) JsonPrimitive("<redacted>") else redact(v)
            })
            is JsonArray -> JsonArray(el.map(::redact))
            else -> el
        }

        fun findString(el: JsonElement, key: String): String? = when (el) {
            is JsonObject -> (el[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: el.values.firstNotNullOfOrNull { findString(it, key) }
            is JsonArray -> el.firstNotNullOfOrNull { findString(it, key) }
            else -> null
        }

        fun findInt(el: JsonElement, key: Regex): Int? = when (el) {
            is JsonObject -> el.entries.firstNotNullOfOrNull { (k, v) -> if (key.containsMatchIn(k)) (v as? JsonPrimitive)?.intOrNull else null }
                ?: el.values.firstNotNullOfOrNull { findInt(it, key) }
            is JsonArray -> el.firstNotNullOfOrNull { findInt(it, key) }
            else -> null
        }

        fun percentile(sorted: List<Double>, p: Double) = if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * p).toInt()]

        fun stats(label: String, c: Int, wall: Double, rs: List<Res>): Step {
            val ok = rs.filter { it.ok }; val t = ok.map { it.totalMs }.sorted()
            val codes = rs.groupingBy { if (it.status == 0) (it.error?.substringBefore(':') ?: "ERR") else it.status.toString() }
                .eachCount().entries.joinToString(" ") { "${it.key}×${it.value}" }
            return Step(label, c, wall, rs.size, ok.size, rs.size - ok.size,
                percentile(t, .5), percentile(t, .95), t.lastOrNull() ?: 0.0, ok.sumOf { it.bytes }, codes)
        }
    }
}
