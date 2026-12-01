package com.elisalas.wristload

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.muntashirakon.adb.AdbPairingRequiredException
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

sealed interface Conn {
    data object Disconnected : Conn
    data class Busy(val what: String) : Conn
    data class Connected(val endpoint: Endpoint, val model: String) : Conn
}

sealed interface ItemStatus {
    data object Waiting : ItemStatus
    data class Installing(val progress: Float) : ItemStatus
    data object Done : ItemStatus
    data class Failed(val reason: String) : ItemStatus
}

data class QueueItem(
    val id: Long,
    val name: String,
    val file: File,
    val meta: ApkMeta? = null,
    val status: ItemStatus = ItemStatus.Waiting,
    /** Non-null for split bundles (.apkm/.xapk/.apks): every APK inside, base first. */
    val parts: List<File>? = null,
)

data class WatchApp(
    val pkg: String,
    val version: String,
    val path: String,
    val system: Boolean,
    val label: String? = null,
    val icon: File? = null,
)

/** An APK sitting in the phone's Downloads. */
data class PhoneApk(val file: File, val meta: ApkMeta)

sealed interface UpdateState {
    data object None : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateState
    data class Ready(val info: UpdateInfo, val apk: File) : UpdateState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx get() = getApplication<Application>()
    private val prefs = app.getSharedPreferences("wristload", Context.MODE_PRIVATE)
    private val finder = WatchFinder(app)
    private val icons = IconStore(app)
    val updater = Updater(app)
    private val adbLock = Mutex()
    private val ids = AtomicLong()
    private var iconJob: Job? = null
    @Volatile private var appsPageVisible = false
    /** e.g. "arm64-v8a,armeabi-v7a,armeabi" — read from the watch on connect. */
    @Volatile private var watchAbis: String? = null

    private val _conn = MutableStateFlow<Conn>(Conn.Disconnected)
    val conn = _conn.asStateFlow()

    private val _queue = MutableStateFlow<List<QueueItem>>(emptyList())
    val queue = _queue.asStateFlow()

    /** Every app on the watch (user + system); the UI filters by [showSystem]. */
    private val _apps = MutableStateFlow<List<WatchApp>?>(null)
    val apps = _apps.asStateFlow()

    private val _showSystem = MutableStateFlow(prefs.getBoolean("showSystem", false))
    val showSystem = _showSystem.asStateFlow()

    private val _appsLoading = MutableStateFlow(false)
    val appsLoading = _appsLoading.asStateFlow()

    private val _iconProgress = MutableStateFlow<String?>(null)
    val iconProgress = _iconProgress.asStateFlow()

    private val _installing = MutableStateFlow(false)
    val installing = _installing.asStateFlow()

    private val _phoneApks = MutableStateFlow<List<PhoneApk>?>(null)
    val phoneApks = _phoneApks.asStateFlow()

    private val _phoneScanning = MutableStateFlow(false)
    val phoneScanning = _phoneScanning.asStateFlow()

    private val _showAllPhoneApks = MutableStateFlow(false)
    val showAllPhoneApks = _showAllPhoneApks.asStateFlow()

    private val _update = MutableStateFlow<UpdateState>(UpdateState.None)
    val update = _update.asStateFlow()

    /** Fired when the user asks to check for updates but no GitHub source is set yet. */
    private val _needsUpdateSource = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val needsUpdateSource = _needsUpdateSource.asSharedFlow()

    fun setUpdateSource(input: String) {
        updater.setSource(input)
        prefs.edit().remove("lastUpdateCheck").apply()
        checkForUpdate(manual = true)
    }

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    val savedHost: String? get() = prefs.getString("host", null)
    /** The watch screen's width in pixels (450 until we've seen the watch). */
    val watchFacePx: Int get() = prefs.getInt("watchPx", FaceMaker.SIZE)
    val isPaired: Boolean get() = prefs.getBoolean("paired", false)

    private fun adb() = WatchAdb.get(ctx)
    /** An app whose native code can't run on the watch's processor. */
    data class AbiProblem(val label: String, val appAbis: Set<String>, val watchAbis: List<String>)
    private val _abiProblems = MutableSharedFlow<AbiProblem>(extraBufferCapacity = 2)
    val abiProblems = _abiProblems.asSharedFlow()

    private fun watchAbiList(): List<String> =
        watchAbis?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    private fun say(msg: String) { Diagnostics.note("msg: $msg"); _messages.tryEmit(msg) }

    /** Watch-side log lines about watch faces and WristLoad (for "Report a problem"). */
    suspend fun watchFaceLog(): String = withContext(Dispatchers.IO) {
        if (_conn.value !is Conn.Connected) return@withContext "(watch not connected)"
        adbLock.withLock {
            runCatching {
                val model = adb().exec("getprop ro.product.model").trim() + " · " + adb().exec("getprop ro.product.cpu.abilist").trim()
                val wear = adb().exec("getprop ro.build.version.release").trim()
                val faces = adb().exec("pm list packages com.elisalas").trim()
                val keys = listOf("watchface", "WatchFace", "watch_face", "Watchface", "wff", "Wff", "WFF", "DWF", "Dwf", "dwf",
                    "elisalas", "face.my", "Complication", "FATAL", "AndroidRuntime")
                val log = adb().exec("logcat -d -t 8000 *:I").lineSequence()
                    .filter { l -> keys.any { it in l } && (" E " in l || " W " in l || "rror" in l || "xception" in l || "ail" in l || "elisalas" in l) }
                    .toList().takeLast(90).joinToString("\n") { it.take(220) }
                "Watch: $model · Wear OS $wear\n$faces\n--- watch log ---\n${log.ifBlank { "(nothing relevant)" }}"
            }.getOrElse { "(couldn't read watch log: ${it.message})" }
        }
    }

    // ---------- Pairing & connection ----------

    /** Pair using only the 6-digit code; the pairing port is found automatically. */
    fun pairAuto(code: String, fallback: Endpoint?) = viewModelScope.launch {
        _conn.value = Conn.Busy("Looking for the watch's pairing screen…")
        val target = fallback ?: withContext(Dispatchers.IO) { finder.findPairing() }.firstOrNull()
        if (target == null) {
            _conn.value = Conn.Disconnected
            say("Couldn't find the pairing screen. Make sure \"Pair new device\" is open on the watch, or enter the IP and port manually.")
            return@launch
        }
        _conn.value = Conn.Busy("Pairing with $target…")
        val ok = withContext(Dispatchers.IO) {
            adbLock.withLock { runCatching { adb().pair(target.host, target.port, code.trim()) } }
        }
        ok.onSuccess {
            prefs.edit().putString("host", target.host).putBoolean("paired", true).apply()
            say("Paired! Connecting…")
            connectInternal(null)
        }.onFailure {
            _conn.value = Conn.Disconnected
            say("Pairing failed: ${it.message ?: it.javaClass.simpleName}. Double-check the code — it changes each time.")
        }
    }

    fun connect(manual: Endpoint? = null) = viewModelScope.launch { connectInternal(manual) }

    /** Places the watch might be listening: mDNS results, what the watch announced, and the last known address. */
    private suspend fun findCandidates(timeoutMs: Long): List<Endpoint> {
        val found = withContext(Dispatchers.IO) { runCatching { finder.findConnect(timeoutMs) }.getOrDefault(emptyList()) }
        val host = savedHost
        return buildList {
            WatchLink.announced()?.let { add(it) }
            // Prefer the watch we paired with; the port changes every time debugging restarts.
            addAll(found.sortedByDescending { it.host == host || it.host == WatchLink.lastAnnouncedHost })
            val lastPort = prefs.getInt("port", -1)
            if (host != null && lastPort > 0) add(Endpoint(host, lastPort))
        }.distinct()
    }

    private suspend fun tryConnect(ep: Endpoint): Result<String> = withContext(Dispatchers.IO) {
        adbLock.withLock {
            runCatching {
                val a = adb()
                runCatching { a.disconnect() }
                a.connect(ep.host, ep.port)
                check(a.isConnected) { "Watch didn't accept the connection" }
                watchAbis = a.exec("getprop ro.product.cpu.abilist").trim().ifEmpty { null }
                // Screen size, so watch faces are built at exactly the watch's resolution (sharp, not stretched).
                runCatching {
                    Regex("""Physical size:\s*(\d+)x(\d+)""").find(a.exec("wm size"))?.let { m ->
                        val side = min(m.groupValues[1].toInt(), m.groupValues[2].toInt())
                        if (side in 300..800) prefs.edit().putInt("watchPx", side).apply()
                    }
                }
                a.exec("getprop ro.product.model").trim().ifEmpty { "Watch" }
            }
        }
    }

    private suspend fun connectInternal(manual: Endpoint?, quiet: Boolean = false) {
        if (_conn.value is Conn.Connected) return
        val say: (String) -> Unit = { if (!quiet) this.say(it) }
        _conn.value = Conn.Busy("Finding your watch…")
        // Over Bluetooth, ask the watch helper to switch Wi-Fi and Wireless debugging on (they turn themselves off).
        val woke = manual == null && isPaired && WatchLink.wake(ctx)
        val deadline = System.currentTimeMillis() + if (woke) WAKE_WAIT_MS else 0L
        var lastError: Throwable? = null
        var round = 0
        do {
            val candidates = if (manual != null) listOf(manual) else findCandidates(if (round == 0) 5_000 else 3_000)
            Diagnostics.note("round ${round + 1}: trying ${candidates.ifEmpty { listOf("nothing found") }.joinToString()} (phone ${WatchFinder.phoneIpv4s().joinToString()})")
            val watchIp = WatchLink.lastAnnouncedHost
            if (manual == null && watchIp != null && WatchFinder.differentNetwork(watchIp, WatchFinder.phoneIpv4s())) {
                _conn.value = Conn.Disconnected
                Diagnostics.note("watch $watchIp is on a different network")
                this.say("Your watch is on a different Wi-Fi network than your phone (watch: $watchIp, phone: ${WatchFinder.phoneIpv4s().joinToString()}). " +
                    "Put both on the same Wi-Fi, then tap Connect.")
                return
            }
            for (ep in candidates) {
                _conn.value = Conn.Busy(if (round == 0) "Connecting to your watch…" else "Waking your watch's Wi-Fi…")
                val result = tryConnect(ep)
                result.onSuccess { model ->
                    prefs.edit().putString("host", ep.host).putInt("port", ep.port).putBoolean("paired", true).apply()
                    _conn.value = Conn.Connected(ep, model)
                    say("Connected to $model")
                    Diagnostics.note("connected to $ep after ${round + 1} round(s), woke=$woke")
                    setUpSteadyConnection()
                    refreshAppsInternal()
                    return
                }
                lastError = result.exceptionOrNull()
                Diagnostics.note("  $ep failed: ${lastError?.javaClass?.simpleName}: ${lastError?.message?.take(100)}")
                if (lastError is AdbPairingRequiredException) break
            }
            if (manual != null || lastError is AdbPairingRequiredException) break
            round++
            if (System.currentTimeMillis() < deadline) {
                _conn.value = Conn.Busy("Waking your watch's Wi-Fi…")
                kotlinx.coroutines.delay(2_000)
            }
        } while (System.currentTimeMillis() < deadline)
        _conn.value = Conn.Disconnected
        val e = lastError
        say(when {
            e is AdbPairingRequiredException -> "This watch hasn't been paired with WristLoad yet. Tap Pair."
            woke && WatchLink.lastAnnouncedHost != null -> "Your watch is on Wi-Fi but didn't let WristLoad in. On the watch, check for an \"Allow wireless debugging on this network?\" message and tap Always allow — or turn Wireless debugging off and on — then tap Connect."
            woke -> "Your watch didn't come onto Wi-Fi. Make sure its Wi-Fi isn't switched off and it's on the same network as your phone."
            e == null -> "No watch found. Turn on Wireless debugging on the watch, then tap Connect. (Once the watch helper is installed, WristLoad does this for you.)"
            else -> "Couldn't connect: ${e.message ?: "unknown error"}"
        })
    }

    /** Watch screen size: 0 = normal, 1 = smaller, 2 = smallest (fits more of a phone app inside the circle). */
    suspend fun watchSize(): Int? = withContext(Dispatchers.IO) {
        if (_conn.value !is Conn.Connected) return@withContext null
        adbLock.withLock {
            runCatching {
                val (phys, over) = parseDensity(adb().exec("wm density"))
                when {
                    over == null || phys == null || over >= phys -> 0
                    over > phys * 0.72 -> 1
                    else -> 2
                }
            }.getOrNull()
        }
    }

    fun setWatchSize(level: Int) = viewModelScope.launch {
        if (_conn.value !is Conn.Connected) { say("Connect to your watch first"); return@launch }
        val out = withContext(Dispatchers.IO) {
            adbLock.withLock {
                runCatching {
                    val phys = parseDensity(adb().exec("wm density")).first ?: error("Couldn't read the watch's screen size")
                    adb().exec(if (level == 0) "wm density reset" else "wm density ${(phys * WATCH_SIZES[level]).toInt()}")
                    Diagnostics.note("watch size $level (physical density $phys)")
                }
            }
        }
        out.onSuccess {
            say(when (level) { 0 -> "Watch screen back to normal size"; 1 -> "Watch screen set to Smaller"; else -> "Watch screen set to Smallest" })
        }.onFailure { say("Couldn't change the screen size: ${it.message}") }
    }

    /** "Physical density: 320\nOverride density: 240" → (320, 240). */
    internal fun parseDensity(out: String): Pair<Int?, Int?> {
        fun find(label: String) = Regex("""$label density:\s*(\d+)""").find(out)?.groupValues?.get(1)?.toIntOrNull()
        return find("Physical") to find("Override")
    }

    /**
     * Once per connection: make sure the watch helper is current and allowed to keep Wi-Fi and Wireless
     * debugging on by itself (switch debugging back on, run without battery limits).
     */
    private suspend fun setUpSteadyConnection() {
        val installed = withContext(Dispatchers.IO) {
            adbLock.withLock {
                runCatching { adb().exec("dumpsys package ${ctx.packageName} | grep versionCode=").trim() }.getOrDefault("")
            }
        }
        val version = Regex("""versionCode=(\d+)""").find(installed)?.groupValues?.get(1)?.toLongOrNull()
        if (version == null || version < bundledWatchVersion) {
            say(if (version == null) "Adding the WristLoad helper to your watch so it stays connected…" else "Updating the watch helper…")
            installWatchCompanion() // grants run when the install finishes
        } else grantHelper()
    }

    /** Asks the watch to switch to a watch face we just installed (Wear OS's own debug command). */
    private suspend fun setActiveFace(pkg: String, label: String) {
        val out = withContext(Dispatchers.IO) {
            adbLock.withLock {
                runCatching {
                    adb().exec("am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE --es operation set-watchface --es watchFaceId $pkg").trim()
                }.getOrElse { it.toString() }
            }
        }
        Diagnostics.note("set-watchface $pkg → ${out.take(120)}")
        say("$label is on your watch. If the face didn't switch, touch and hold the watch face, swipe to the end, tap +, and pick $label.")
    }

    private suspend fun grantHelper() = withContext(Dispatchers.IO) {
        adbLock.withLock {
            val pkg = ctx.packageName
            for (cmd in listOf(
                "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS",
                "pm grant $pkg android.permission.POST_NOTIFICATIONS",
                "cmd deviceidle whitelist +$pkg",
            )) runCatching { adb().exec(cmd) }.onSuccess { Diagnostics.note("$cmd → ${it.trim().take(80)}") }
        }
        WatchLink.wake(ctx) // start holding Wi-Fi right away
    }

    fun disconnect() = viewModelScope.launch(Dispatchers.IO) {
        iconJob?.cancel()
        adbLock.withLock { runCatching { adb().disconnect() } }
        _conn.value = Conn.Disconnected
        _apps.value = null
        _iconProgress.value = null
    }

    fun forgetWatch() {
        prefs.edit().remove("host").remove("port").remove("paired").apply()
        disconnect()
    }

    private fun lostConnection(e: Throwable) {
        if (!adb().isConnected) {
            _iconProgress.value = null
            viewModelScope.launch { autoReconnect() }
        } else {
            say(e.message ?: "Something went wrong")
        }
    }

    // ---------- Staying connected ----------

    @Volatile private var foreground = false
    @Volatile private var reconnecting = false
    private var keepAliveJob: Job? = null

    /** The app is on screen (true) or in the background (false). */
    fun setForeground(visible: Boolean) {
        foreground = visible
        keepAliveJob?.cancel()
        if (!visible) return
        keepAliveJob = viewModelScope.launch {
            // Check right away when coming back to the app, then every 15 s. The small amount of
            // traffic also keeps the watch's Wi-Fi from going to sleep while WristLoad is open.
            if (_conn.value is Conn.Disconnected && isPaired) connectInternal(null, quiet = true)
            var rounds = 0
            while (isActive && foreground) {
                // Ask the watch to keep holding Wi-Fi while WristLoad is open (it lets go 5 min after the last ask).
                if (_conn.value is Conn.Connected && rounds++ % RENEW_EVERY == 0) WatchLink.wake(ctx)
                if (_conn.value is Conn.Connected && !_installing.value && !adbLock.isLocked && !ping()) autoReconnect()
                kotlinx.coroutines.delay(KEEPALIVE_MS)
            }
        }
    }

    /** Quick "are you there?" with a time limit; a dead connection is dropped instead of hanging. */
    private suspend fun ping(): Boolean = withContext(Dispatchers.IO) {
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val watchdog = launch {
            kotlinx.coroutines.delay(PING_TIMEOUT_MS)
            if (!done.get()) runCatching { adb().disconnect() }
        }
        val ok = adbLock.withLock { runCatching { adb().exec("echo ok").contains("ok") }.getOrDefault(false) }
        done.set(true); watchdog.cancel()
        ok
    }

    /** Finds the watch again (its port can change) and reconnects. Returns true when connected. */
    suspend fun autoReconnect(): Boolean {
        if (reconnecting) {
            while (reconnecting) kotlinx.coroutines.delay(200)
            return _conn.value is Conn.Connected
        }
        reconnecting = true
        try {
            iconJob?.cancel()
            withContext(Dispatchers.IO) { adbLock.withLock { runCatching { adb().disconnect() } } }
            repeat(RECONNECT_TRIES) { attempt ->
                _conn.value = Conn.Busy("Reconnecting to your watch…")
                connectInternal(null, quiet = true)
                if (_conn.value is Conn.Connected) return true
                if (attempt < RECONNECT_TRIES - 1) kotlinx.coroutines.delay(3_000)
            }
            _conn.value = Conn.Disconnected
            say("Lost the watch. Make sure it's awake and on Wi-Fi with Wireless debugging on, then tap Connect.")
            return false
        } finally {
            reconnecting = false
        }
    }

    // ---------- Install queue ----------

    fun addApks(uris: List<Uri>) = viewModelScope.launch(Dispatchers.IO) {
        var added = 0
        for (uri in uris) {
            runCatching {
                val name = displayName(uri) ?: "app-${System.currentTimeMillis()}.apk"
                val id = ids.incrementAndGet()
                val file = queueFile(id)
                ctx.contentResolver.openInputStream(uri)!!.use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                enqueue(id, name, file)
                added++
            }.onFailure { say(it.message ?: "Couldn't read that file") }
        }
        if (added > 0) say("Added $added APK${if (added == 1) "" else "s"}")
    }

    /** One-tap install from the "On this phone" list. */
    fun installFromPhone(apk: PhoneApk) = viewModelScope.launch {
        if (_conn.value !is Conn.Connected) { say("Connect to your watch first"); return@launch }
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val id = ids.incrementAndGet()
                val file = queueFile(id)
                apk.file.copyTo(file, overwrite = true)
                enqueue(id, apk.file.name, file)
            }.isSuccess
        }
        if (ok) installAll() else say("Couldn't read ${apk.file.name}")
    }

    /** Copies an app installed on this phone (base + split APKs) to the watch. */
    fun sendInstalledApp(app: InstalledApp) = viewModelScope.launch {
        if (_conn.value !is Conn.Connected) { say("Connect to your watch first"); return@launch }
        val watch = watchAbiList()
        val appAbis = withContext(Dispatchers.IO) { PhoneApps.abisOf(app.files) }
        Diagnostics.note("send ${app.pkg}: app abis=$appAbis watch abis=$watch")
        if (appAbis.isNotEmpty() && watch.isNotEmpty() && appAbis.none { it in watch }) {
            _abiProblems.tryEmit(AbiProblem(app.label, appAbis, watch)); return@launch
        }
        say("Getting ${app.label} ready…")
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val id = ids.incrementAndGet()
                val file = queueFile(id)
                app.files.first().copyTo(file, overwrite = true)
                var parts: List<File>? = null
                if (app.isBundle) {
                    val dir = File(ctx.cacheDir, "queue/$id-parts").apply { deleteRecursively(); mkdirs() }
                    parts = app.files.mapIndexed { i, f -> f.copyTo(File(dir, if (i == 0) "base.apk" else f.name), overwrite = true) }
                }
                val meta = ApkInfo.parse(ctx, file, File(ctx.cacheDir, "queue/$id.png"))
                Diagnostics.note("send ${app.pkg} ${app.version}: ${app.files.joinToString { it.name }}")
                _queue.update { it + QueueItem(id, app.label, file, meta, parts = parts) }
            }.onFailure { say("Couldn't copy ${app.label}: ${it.message}") }.isSuccess
        }
        if (ok) installAll()
    }

    /** Installs the PC Stream watch app that ships inside WristLoad. */
    fun installWatchCompanion() = installBundled(WATCH_APK_ASSET, "WristLoad watch helper")

    /** Installs Photo Face, the watch face that ships inside WristLoad. */
    fun installPhotoFace() = installBundled(FACE_APK_ASSET, "Photo Face")

    /** Installs a watch face the face maker just built. */
    fun installMadeFace(apk: File, label: String) = viewModelScope.launch {
        if (_conn.value !is Conn.Connected) { say("Connect to your watch first"); return@launch }
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val id = ids.incrementAndGet()
                val file = queueFile(id)
                apk.copyTo(file, overwrite = true)
                enqueue(id, label, file)
            }.onFailure { say("Couldn't prepare $label: ${it.message}") }.isSuccess
        }
        if (ok) installAll()
    }

    private fun installBundled(asset: String, label: String) = viewModelScope.launch {
        if (_conn.value !is Conn.Connected) { say("Connect to your watch first"); return@launch }
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val id = ids.incrementAndGet()
                val file = queueFile(id)
                ctx.assets.open(asset).use { input -> file.outputStream().use { input.copyTo(it) } }
                enqueue(id, label, file)
            }.onFailure { say("Couldn't prepare $label: ${it.message}") }.isSuccess
        }
        if (ok) installAll()
    }

    private fun bundledVersion(asset: String): Long = runCatching {
        val f = File(ctx.cacheDir, "bundled-$asset")
        ctx.assets.open(asset).use { input -> f.outputStream().use { input.copyTo(it) } }
        ApkInfo.parse(ctx, f, null)?.versionCode.also { f.delete() }
    }.getOrNull() ?: 0L

    /** Version code of the watch app bundled in this build. */
    val bundledWatchVersion: Long by lazy { bundledVersion(WATCH_APK_ASSET) }
    val bundledFaceVersion: Long by lazy { bundledVersion(FACE_APK_ASSET) }

    private fun queueFile(id: Long) = File(File(ctx.cacheDir, "queue").apply { mkdirs() }, "$id.apk")

    private fun enqueue(id: Long, name: String, file: File) {
        val kind = if (looksLikeApk(file)) Bundles.kindOf(file) else Bundles.Kind.UNKNOWN
        if (kind == Bundles.Kind.UNKNOWN) {
            file.delete()
            error("$name isn't an APK or app bundle")
        }
        var parts: List<File>? = null
        var metaSource = file
        if (kind == Bundles.Kind.BUNDLE) {
            parts = Bundles.extract(file, File(ctx.cacheDir, "queue/$id-parts"))
            metaSource = parts.first()
        }
        val meta = ApkInfo.parse(ctx, metaSource, File(ctx.cacheDir, "queue/$id.png"))
        if (meta != null && !meta.isWatchApp && meta.pkg != ctx.packageName) {
            say("Heads up: ${meta.label} is a phone app — it may not run on the watch")
        }
        _queue.update { it + QueueItem(id, name, file, meta, parts = parts) }
    }

    private fun deleteItemFiles(item: QueueItem) {
        item.file.delete()
        File(ctx.cacheDir, "queue/${item.id}-parts").deleteRecursively()
    }

    fun remove(item: QueueItem) {
        if (item.status is ItemStatus.Installing) return
        deleteItemFiles(item)
        _queue.update { q -> q.filterNot { it.id == item.id } }
    }

    fun clearFinished() {
        val done = _queue.value.filter { it.status is ItemStatus.Done }
        done.forEach { deleteItemFiles(it) }
        _queue.update { q -> q.filter { it.status !is ItemStatus.Done } }
    }

    fun installAll(isRetry: Boolean = false): Job = viewModelScope.launch {
        var retryAfterReconnect = false
        if (_conn.value !is Conn.Connected) { say("Connect to your watch first"); return@launch }
        if (_installing.value) return@launch
        _installing.value = true
        iconJob?.cancel() // finish any icon download first; don't start new ones
        try {
            val todo = _queue.value.filter { it.status is ItemStatus.Waiting || it.status is ItemStatus.Failed }
            if (todo.isEmpty()) { say("Nothing to install"); return@launch }
            var ok = 0
            for (item in todo) {
                setStatus(item.id, ItemStatus.Installing(WAITING))
                val lastProgressAt = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
                var stalled = false
                // If the watch stops answering mid-transfer, drop the connection so we fail clearly instead of hanging.
                val watchdog = launch(Dispatchers.IO) {
                    while (isActive) {
                        kotlinx.coroutines.delay(5_000)
                        if (System.currentTimeMillis() - lastProgressAt.get() > STALL_MS) {
                            stalled = true
                            runCatching { adb().disconnect() }
                            break
                        }
                    }
                }
                val result = withContext(Dispatchers.IO) {
                    adbLock.withLock {
                        lastProgressAt.set(System.currentTimeMillis())
                        setStatus(item.id, ItemStatus.Installing(0f))
                        runCatching {
                            val progress = { p: Float ->
                                lastProgressAt.set(System.currentTimeMillis())
                                setStatus(item.id, ItemStatus.Installing(p))
                            }
                            val parts = item.parts
                            if (parts != null) adb().installMultiple(Bundles.select(parts, watchAbis), progress)
                            else adb().install(item.file, progress)
                        }
                    }
                }
                watchdog.cancel()
                Diagnostics.note("install ${item.name}: ${result.getOrNull()?.take(120) ?: result.exceptionOrNull()?.toString()}")
                result.onSuccess { out ->
                    if (out.contains("Success")) {
                        ok++; setStatus(item.id, ItemStatus.Done)
                        if (item.meta?.pkg == ctx.packageName) grantHelper()
                        item.meta?.pkg?.takeIf { it.startsWith("$FACE_PREFIX.") }?.let { setActiveFace(it, item.meta.label) }
                    } else {
                        setStatus(item.id, ItemStatus.Failed(friendlyError(out)))
                    }
                }.onFailure {
                    setStatus(item.id, ItemStatus.Failed(
                        if (stalled) "The watch stopped responding. Make sure it's awake and on Wi-Fi, then tap Install again."
                        else it.message ?: "Transfer failed"
                    ))
                    if (!adb().isConnected) {
                        // Connection dropped mid-install: reconnect and try the remaining apps once more.
                        if (!isRetry && autoReconnect()) retryAfterReconnect = true
                        return@launch
                    }
                    lostConnection(it)
                }
            }
            say(if (todo.size == 1) (if (ok == 1) "Installed ${todo[0].meta?.label ?: todo[0].name}" else "Install failed") else "Installed $ok of ${todo.size}")
            refreshAppsInternal()
        } finally {
            _installing.value = false
            startIconLoading()
            if (retryAfterReconnect) installAll(isRetry = true)
        }
    }

    private fun setStatus(id: Long, s: ItemStatus) =
        _queue.update { q -> q.map { if (it.id == id) it.copy(status = s) else it } }

    // ---------- Watch apps ----------

    fun refreshApps() = viewModelScope.launch { refreshAppsInternal() }

    /** Names/icons are only fetched while the Watch apps page is open, so they never slow down installs. */
    fun setAppsPageVisible(visible: Boolean) {
        appsPageVisible = visible
        if (visible) startIconLoading() else { iconJob?.cancel(); _iconProgress.value = null }
    }

    fun setShowSystem(show: Boolean) {
        _showSystem.value = show
        prefs.edit().putBoolean("showSystem", show).apply()
        startIconLoading()
    }

    private suspend fun refreshAppsInternal() {
        if (_conn.value !is Conn.Connected) return
        _appsLoading.value = true
        val result = withContext(Dispatchers.IO) {
            adbLock.withLock {
                runCatching {
                    parsePackages(adb().exec("pm list packages -3 -f --show-versioncode"), system = false) +
                        parsePackages(adb().exec("pm list packages -s -f --show-versioncode"), system = true)
                }
            }
        }
        _appsLoading.value = false
        result.onSuccess { list ->
            _apps.value = list.map { a ->
                a.copy(label = icons.label(a.pkg, a.version), icon = icons.icon(a.pkg, a.version))
            }.sortedWith(compareBy({ it.system }, { (it.label ?: it.pkg).lowercase() }))
            startIconLoading()
        }.onFailure { lostConnection(it) }
    }

    /** Lines look like: package:/data/app/~~x==/com.foo-y==/base.apk=com.foo versionCode:12 */
    internal fun parsePackages(out: String, system: Boolean): List<WatchApp> =
        out.lineSequence().map { it.trim() }.filter { it.startsWith("package:") }.mapNotNull { line ->
            val body = line.removePrefix("package:")
            val verIdx = body.lastIndexOf(" versionCode:")
            val left = if (verIdx >= 0) body.substring(0, verIdx) else body
            val ver = if (verIdx >= 0) body.substring(verIdx + 13).trim() else ""
            val eq = left.lastIndexOf('=')
            if (eq <= 0) null else WatchApp(left.substring(eq + 1), ver, left.substring(0, eq), system)
        }.toList()

    /** Pulls each app's APK once to read its real name and icon, then caches them. */
    private fun startIconLoading() {
        iconJob?.cancel()
        if (!appsPageVisible || _installing.value) return
        val all = _apps.value ?: return
        val todo = all.filter { !it.system || _showSystem.value }
            .filter { !icons.known(it.pkg, it.version) }
        if (todo.isEmpty()) { _iconProgress.value = null; return }
        iconJob = viewModelScope.launch {
            try {
                todo.forEachIndexed { i, app ->
                    if (!isActive || _conn.value !is Conn.Connected) return@launch
                    _iconProgress.value = "Loading names & icons ${i + 1}/${todo.size}"
                    val meta = withContext(Dispatchers.IO) {
                        adbLock.withLock { runCatching { fetchMeta(app) } }
                    }
                    meta.onSuccess { m ->
                        if (m != null) {
                            _apps.update { list ->
                                list?.map { if (it.pkg == app.pkg) it.copy(label = m.label, icon = m.icon) else it }
                            }
                        }
                    }.onFailure {
                        if (!adb().isConnected) { lostConnection(it); return@launch }
                        icons.skip(app.pkg, app.version)
                    }
                }
            } finally {
                _iconProgress.value = null
            }
        }
    }

    private fun fetchMeta(app: WatchApp): ApkMeta? {
        val size = adb().remoteSize(app.path)
        if (size <= 0 || size > MAX_ICON_PULL) {
            icons.skip(app.pkg, app.version); return null
        }
        val tmp = File(ctx.cacheDir, "pull/${app.pkg}.apk")
        try {
            adb().pull(app.path, tmp)
            val meta = ApkInfo.parse(ctx, tmp, icons.iconFileFor(app.pkg, app.version))
            if (meta == null) icons.skip(app.pkg, app.version) else icons.save(app.pkg, app.version, meta.label)
            return meta
        } finally {
            tmp.delete()
        }
    }

    fun uninstall(app: WatchApp) = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            adbLock.withLock { runCatching { adb().exec("cmd package uninstall ${app.pkg}") } }
        }
        result.onSuccess { out ->
            if (out.contains("Success")) {
                say("Uninstalled ${app.label ?: app.pkg}")
                _apps.update { list -> list?.filterNot { it.pkg == app.pkg } }
            } else say("Uninstall failed: ${out.trim()}")
        }.onFailure { lostConnection(it) }
    }

    fun launch(app: WatchApp) = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            adbLock.withLock {
                runCatching { adb().exec("monkey -p ${app.pkg} -c android.intent.category.LAUNCHER 1") }
            }
        }
        result.onSuccess { out ->
            if (out.contains("No activities found")) say("${app.label ?: app.pkg} has no screen to open (probably a watch face or service)")
            else say("Opened ${app.label ?: app.pkg} on the watch")
        }.onFailure { lostConnection(it) }
    }

    // ---------- APKs on this phone ----------

    fun setShowAllPhoneApks(show: Boolean) { _showAllPhoneApks.value = show }

    fun scanPhone() = viewModelScope.launch {
        if (!hasFilesAccess()) { _phoneApks.value = null; return@launch }
        _phoneScanning.value = true
        val found = withContext(Dispatchers.IO) {
            val root = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val iconDir = File(ctx.cacheDir, "phone_icons").apply { mkdirs() }
            root.walkTopDown().maxDepth(3)
                .filter { it.isFile && it.extension.lowercase() in setOf("apk", "apkm", "xapk", "apks") }
                .mapNotNull { f ->
                    val key = "${f.name}_${f.length()}_${f.lastModified()}".hashCode().toUInt().toString(16)
                    val source = if (f.extension.equals("apk", true)) f
                    else File(ctx.cacheDir, "phone_bundles/$key.apk").let { cached ->
                        if (cached.exists()) cached else Bundles.extractBase(f, cached)
                    }
                    source?.let { ApkInfo.parse(ctx, it, File(iconDir, "$key.png")) }?.let { PhoneApk(f, it) }
                }
                .sortedByDescending { it.file.lastModified() }
                .toList()
        }
        _phoneApks.value = found
        _phoneScanning.value = false
    }

    // ---------- Self-update ----------

    fun checkForUpdate(manual: Boolean) = viewModelScope.launch {
        if (!updater.enabled) { if (manual) _needsUpdateSource.tryEmit(Unit); return@launch }
        val last = prefs.getLong("lastUpdateCheck", 0)
        if (!manual && System.currentTimeMillis() - last < 3 * 3600_000L) return@launch
        val result = withContext(Dispatchers.IO) { runCatching { updater.check() } }
        prefs.edit().putLong("lastUpdateCheck", System.currentTimeMillis()).apply()
        result.onSuccess { info ->
            if (info != null) _update.value = UpdateState.Available(info)
            else if (manual) say("You're on the latest version (${BuildConfig.VERSION_NAME})")
        }.onFailure { if (manual) say("Couldn't check for updates: ${it.message}") }
    }

    fun downloadUpdate() = viewModelScope.launch {
        val info = when (val s = _update.value) {
            is UpdateState.Available -> s.info
            else -> return@launch
        }
        _update.value = UpdateState.Downloading(info, 0f)
        val result = withContext(Dispatchers.IO) {
            runCatching { updater.download(info) { p -> _update.value = UpdateState.Downloading(info, p) } }
        }
        result.onSuccess { _update.value = UpdateState.Ready(info, it) }
            .onFailure {
                _update.value = UpdateState.Available(info)
                say("Download failed: ${it.message}")
            }
    }

    fun dismissUpdate() { _update.value = UpdateState.None }

    // ---------- Helpers ----------

    private fun displayName(uri: Uri): String? =
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    /** APKs are zip files: check the "PK" magic bytes. */
    private fun looksLikeApk(f: File): Boolean = runCatching {
        f.inputStream().use { val b = ByteArray(2); it.read(b) == 2 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() }
    }.getOrDefault(false)

    private fun friendlyError(out: String): String {
        val code = Regex("\\[(INSTALL_[A-Z_]+)").find(out)?.groupValues?.get(1)
        return when (code) {
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE" -> "A different-signed version is already on the watch — uninstall it first"
            "INSTALL_FAILED_VERSION_DOWNGRADE" -> "Watch already has a newer version"
            "INSTALL_FAILED_OLDER_SDK" -> "App needs a newer Wear OS version"
            "INSTALL_FAILED_NO_MATCHING_ABIS" -> "This version is built for a different processor. Your watch needs the ${watchAbiList().firstOrNull()?.let { PhoneApps.abiName(it) } ?: "watch's"} version"
            "INSTALL_FAILED_INSUFFICIENT_STORAGE" -> "Watch is out of storage"
            "INSTALL_PARSE_FAILED_NO_CERTIFICATES" -> "APK isn't signed"
            "INSTALL_FAILED_MISSING_SHARED_LIBRARY" -> "App needs a library the watch doesn't have (phone-only app?)"
            null -> out.ifBlank { "Unknown error" }.take(200)
            else -> code
        }
    }

    companion object {
        private const val MAX_ICON_PULL = 50L * 1024 * 1024
        const val WATCH_APK_ASSET = "wristload-watch.apk"
        const val FACE_APK_ASSET = "photo-face.apk"
        const val FACE_PACKAGE = "com.elisalas.wristload.face.photo"
        /** Installing(progress) value meaning "waiting for the watch to be free". */
        const val WAITING = -1f
        private const val STALL_MS = 45_000L
        private const val KEEPALIVE_MS = 15_000L
        private const val PING_TIMEOUT_MS = 8_000L
        private const val RECONNECT_TRIES = 2
        private const val WAKE_WAIT_MS = 25_000L
        private const val FACE_PREFIX = "com.elisalas.wristload.face"
        private val WATCH_SIZES = floatArrayOf(1f, 0.8f, 0.62f)
        private const val RENEW_EVERY = 8 // keep-alive rounds (15 s each) between Wi-Fi hold renewals
    }
}
