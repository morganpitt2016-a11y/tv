package com.morgan.minimallauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The TV's own AI, running on the TV itself - nothing you say leaves the house.
 *
 *  - The engine: llama.cpp (MIT), built from its official source at a pinned commit as one self-contained 64-bit
 *    program (libtvbrain.so). The TV's apps are 32-bit but its kernel is 64-bit, and 64-bit is 7-20x faster here, so
 *    it runs as its own process, reached only from this app (127.0.0.1, with a key made fresh each start).
 *  - The model: LFM2.5-350M (Liquid AI), downloaded the first time it's needed and checked against its published
 *    SHA-256 fingerprint - nothing unchecked is ever used.
 *
 * It's small and quick (answers in a second or two), so it's used for understanding what you asked, in a strict
 * form, not for knowing things.
 */
object Brain {
    private const val MODEL_NAME = "LFM2.5-350M-Q4_0.gguf"
    private const val MODEL_URL = "https://huggingface.co/LiquidAI/LFM2.5-350M-GGUF/resolve/main/$MODEL_NAME"
    private const val MODEL_SHA = "85e32858daafad55b7bcd6b97a1343ee0661188e8036f9862d14d6b563142f50"

    @Volatile private var proc: Process? = null
    @Volatile private var port = 0
    @Volatile private var key = ""
    @Volatile var lastError: String? = null
        private set
    @Volatile private var lastUsed = 0L
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private fun exe(c: Context) = File(c.applicationInfo.nativeLibraryDir, "libtvbrain.so")
    private fun modelFile(c: Context) = File(c.filesDir, "brain/$MODEL_NAME")

    /** This TV can run it: the program is here, the kernel is 64-bit, and there's memory for it (not the Fire Stick). */
    fun supported(c: Context): Boolean {
        if (!exe(c).exists()) return false
        val arch = System.getProperty("os.arch").orEmpty()
        if (arch != "armv8l" && arch != "aarch64") return false
        val mi = android.app.ActivityManager.MemoryInfo()
        (c.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        return mi.totalMem > 1_500_000_000L
    }

    fun modelReady(c: Context) = modelFile(c).length() > 100_000_000L

    /** Fetch the model if it isn't here (blocking - off the main thread). True once it's ready. */
    @Synchronized fun ensureModel(c: Context): Boolean {
        if (modelReady(c)) return true
        if (c.filesDir.usableSpace < 300L * 1024 * 1024) { lastError = "not enough space on this TV (needs about 300 MB free)"; return false }
        val dir = File(c.filesDir, "brain").apply { mkdirs() }
        val tmp = File(dir, ".incoming")
        try {
            val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000; conn.readTimeout = 30_000; conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", Net.USER_AGENT)
            if (conn.responseCode !in 200..299) throw java.io.IOException("HTTP ${conn.responseCode}")
            val md = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input -> tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n); out.write(buf, 0, n) }
            } }
            conn.disconnect()
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (got != MODEL_SHA) throw SecurityException("fingerprint didn't match")
            if (!tmp.renameTo(modelFile(c))) throw java.io.IOException("couldn't move into place")
            return true
        } catch (e: Exception) {
            lastError = "${e.javaClass.simpleName}: ${e.message}"
            tmp.delete()
            return false
        }
    }

    /** Start the engine if it isn't running (blocking - off the main thread). True once it answers. */
    @Synchronized fun start(c: Context): Boolean {
        if (proc?.isAlive == true && healthy()) { lastUsed = now(); return true }
        stop()
        if (!supported(c)) { lastError = "this TV can't run it"; return false }
        if (!ensureModel(c)) return false
        port = java.net.ServerSocket(0).use { it.localPort }
        key = java.util.UUID.randomUUID().toString().replace("-", "")
        val log = File(c.cacheDir, "brain.log")
        // Android keeps each thread in a group of cores: an idle app's helpers get 1-2 of the TV's 4, and a program
        // stays in the group of the thread that started it. So it's started from the app's main thread (all 4 cores
        // while you're using the TV), with as many workers as cores it actually has - 4 workers on 2 cores crawl.
        val started = java.util.concurrent.CountDownLatch(1)
        var threads = 2
        val spawn = Runnable {
            try {
                threads = cores().coerceIn(1, 4)
                proc = ProcessBuilder(exe(c).path, "-m", modelFile(c).path, "--host", "127.0.0.1", "--port", port.toString(),
                    "--api-key", key, "-c", "1024", "-np", "1", "-t", threads.toString(), "-tb", threads.toString(), "--no-webui")
                    .redirectErrorStream(true).redirectOutput(log).start()
            } catch (e: Exception) { lastError = "couldn't start: ${e.message}" }
            finally { started.countDown() }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) spawn.run() else main.post(spawn)
        started.await(5, java.util.concurrent.TimeUnit.SECONDS)
        if (proc == null) return false
        startedWith = threads
        val t0 = now()
        while (now() - t0 < 30_000) {
            if (proc?.isAlive != true) { lastError = "stopped: " + log.readText().takeLast(300); proc = null; return false }
            if (healthy()) { lastUsed = now(); scheduleIdleStop(); return true }
            Thread.sleep(250)
        }
        lastError = "too slow to start"; stop(); return false
    }

    /** Cores the calling thread may use (its group), e.g. "0-3" → 4. */
    private fun cores(): Int = try {
        val list = File("/proc/self/task/${android.os.Process.myTid()}/status").readLines().first { it.startsWith("Cpus_allowed_list") }.substringAfter(':').trim()
        list.split(',').sumOf { r -> r.split('-').let { if (it.size == 2) it[1].trim().toInt() - it[0].trim().toInt() + 1 else 1 } }
    } catch (_: Exception) { 2 }

    /** How many workers it was started with (for the log). */
    @Volatile var startedWith = 0
        private set

    /** Stop it (films need the memory). */
    @Synchronized fun stop() { try { proc?.destroy() } catch (_: Exception) {}; proc = null }

    private fun now() = android.os.SystemClock.uptimeMillis()

    /** Unused for 10 minutes: give the memory back. */
    private fun scheduleIdleStop() {
        main.removeCallbacksAndMessages("idle")
        main.postAtTime({ if (now() - lastUsed > 9 * 60_000) Thread { stop() }.start() else scheduleIdleStop() }, "idle", now() + 10 * 60_000)
    }

    private fun healthy(): Boolean = try {
        val conn = URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection
        conn.connectTimeout = 500; conn.readTimeout = 1000
        conn.setRequestProperty("Authorization", "Bearer $key")
        val ok = conn.responseCode == 200; conn.disconnect(); ok
    } catch (_: Exception) { false }

    /**
     * Ask it something (blocking - off the main thread). With [schema], the answer is forced into that JSON shape -
     * the engine won't let it write anything else. Null if it couldn't answer.
     */
    fun ask(c: Context, system: String, user: String, schema: JSONObject? = null, maxTokens: Int = 80, timeoutMs: Int = 30_000): String? {
        if (!start(c)) return null
        lastUsed = now()
        return try {
            val body = JSONObject()
                .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)))
                .put("max_tokens", maxTokens).put("temperature", 0.1).put("cache_prompt", true)
            if (schema != null) body.put("response_format", JSONObject().put("type", "json_schema")
                .put("json_schema", JSONObject().put("name", "reply").put("schema", schema)))
            val conn = URL("http://127.0.0.1:$port/v1/chat/completions").openConnection() as HttpURLConnection
            conn.connectTimeout = 2000; conn.readTimeout = timeoutMs; conn.requestMethod = "POST"; conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $key"); conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
        } catch (e: Exception) { lastError = "${e.javaClass.simpleName}: ${e.message}"; null }
    }

    /** For the TV's log: can it run here, and how fast does it answer. */
    fun selfTest(c: Context): String {
        val sb = StringBuilder()
        sb.append("program: ${exe(c).exists()} (${exe(c).length() / 1_000_000} MB) · arch ${System.getProperty("os.arch")} · supported ${supported(c)}\n")
        val t0 = now()
        if (!start(c)) return sb.append("start failed: $lastError").toString()
        sb.append("started in ${(now() - t0) / 1000.0}s on $startedWith cores\n")
        val t1 = now()
        val plain = ask(c, "Answer in a few words.", "What colour is the sky?", null, 20, 120_000)
        sb.append("plain answer in ${(now() - t1) / 1000.0}s: $plain\n")
        val t2 = now()
        val r = ask(c, "Reply with JSON only.", "make the lights a warm dim orange",
            JSONObject("""{"type":"object","properties":{"action":{"type":"string","enum":["lights","play","channel","answer"]},"value":{"type":"string"}},"required":["action","value"]}"""), 40, 120_000)
        sb.append("form answer in ${(now() - t2) / 1000.0}s: $r\n")
        // The engine's own timings (prompt read / words written per second) from its log.
        val log = File(c.cacheDir, "brain.log").takeIf { it.exists() }?.readLines().orEmpty()
        sb.append(log.filter { it.contains("eval time") || it.contains("prompt") && it.contains("tokens") || it.contains("error", true) || it.contains("system_info") || it.contains("n_threads") }.takeLast(12).joinToString("\n"))
        return sb.toString()
    }
}
