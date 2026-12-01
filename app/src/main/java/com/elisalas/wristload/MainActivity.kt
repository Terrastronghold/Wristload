package com.elisalas.wristload

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.elisalas.wristload.databinding.ActivityMainBinding
import com.elisalas.wristload.databinding.DialogManualBinding
import com.elisalas.wristload.databinding.DialogPairBinding
import com.elisalas.wristload.databinding.ItemQueueBinding
import com.elisalas.wristload.databinding.ItemStepBinding
import androidx.activity.OnBackPressedCallback
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    enum class Page(val title: String) { HOME("WristLoad"), INSTALL("Install apps"), APPS("Watch apps"), PC("PC Stream"), FACES("Watch faces"), EDITOR("My Face") }
    private var page = Page.HOME
    private val backToHome = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = showPage(if (page == Page.EDITOR) Page.FACES else Page.HOME)
    }

    private lateinit var b: ActivityMainBinding
    private val vm: MainViewModel by viewModels()
    private val filter = MutableStateFlow("")

    private lateinit var appsAdapter: WatchAppAdapter
    private lateinit var phoneAdapter: PhoneApkAdapter

    private val pickArt = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            val name = runCatching {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { PcStream.saveArt(this@MainActivity, uri, name) }.isSuccess
            }
            snack(if (ok) "Saved ${name ?: "file"} for the watch button" else "Couldn't read that file")
            renderPcCard()
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val pickApks = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        routeIncoming(uris)
    }

    /** Files arriving by picker, share or "Open with": .art files set up PC Stream, everything else gets installed. */
    private fun routeIncoming(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val (artFiles, apps) = uris.partition { isArtFile(it) }
        artFiles.lastOrNull()?.let { uri ->
            val name = runCatching {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Desktop.art"
            runCatching { PcStream.saveArt(this, uri, name) }
                .onSuccess { snack("PC Stream will open \"${name.removeSuffix(".art")}\""); showPage(Page.PC) }
                .onFailure { snack("Couldn't read that file") }
        }
        if (apps.isNotEmpty()) {
            vm.addApks(apps)
            showPage(Page.INSTALL)
        }
    }

    /** Artemis launcher files are small text files starting with "# Artemis app entry" / "[host_uuid]". */
    private fun isArtFile(uri: Uri): Boolean = runCatching {
        contentResolver.openInputStream(uri)?.use { s ->
            val head = ByteArray(512).let { b -> String(b, 0, s.read(b).coerceAtLeast(0)) }
            head.contains("[host_uuid]") || head.contains("[host_name]") || head.startsWith("# Artemis")
        } ?: false
    }.getOrDefault(false)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("page", page.name)
    }

    // ---------- Pages ----------

    private fun showPage(p: Page, animate: Boolean = true) {
        page = p
        val views = mapOf(Page.HOME to b.pageHome, Page.INSTALL to b.pageInstall, Page.APPS to b.pageApps, Page.PC to b.pagePc, Page.FACES to b.pageFaces, Page.EDITOR to b.pageEditor)
        for ((k, v) in views) {
            if (k == p) {
                v.visibility = View.VISIBLE
                if (animate) { v.alpha = 0f; v.translationY = 24f; v.animate().alpha(1f).translationY(0f).setDuration(180).start() }
            } else v.visibility = View.GONE
        }
        b.toolbar.title = p.title
        b.toolbar.navigationIcon = if (p == Page.HOME) null else ContextCompat.getDrawable(this, R.drawable.ic_arrow_back)
        b.toolbar.subtitle = null
        backToHome.isEnabled = p != Page.HOME
        b.scroller.scrollTo(0, 0)
        vm.setAppsPageVisible(p == Page.APPS)
        if (p == Page.PC) renderPcCard()
        if (p == Page.FACES) renderFaces()
        if (p == Page.HOME) renderHomeTiles()
    }

    private fun renderHomeTiles() {
        val connected = vm.conn.value is Conn.Connected
        val pending = vm.queue.value.count { it.status !is ItemStatus.Done }
        val installing = vm.queue.value.firstOrNull { it.status is ItemStatus.Installing }
        val watchApks = vm.phoneApks.value?.count { it.meta.isWatchApp } ?: 0
        b.tileInstallSub.text = when {
            installing != null -> "Installing ${installing.meta?.label ?: installing.name}…"
            pending > 0 -> "$pending ready to install"
            watchApks > 0 -> "$watchApks watch app${if (watchApks == 1) "" else "s"} in Downloads"
            else -> "Put apps on your watch"
        }
        val userApps = vm.apps.value?.count { !it.system }
        b.tileAppsSub.text = when {
            !connected -> "Connect to see them"
            userApps == null -> "Loading…"
            else -> "$userApps installed"
        }
        val done = pcSteps().count { it.done }
        b.tilePcSub.text = if (done == 4) "Ready · double-press the top button" else "Setup: $done of 4 done"
        val madeCount = madeSlots().size
        b.tileFacesSub.text = if (madeCount > 0) "$madeCount made · tap to make more" else "Your picture, your colors"
    }

    private fun showEmptySlot() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Room for a new tool")
            .setMessage("Ask Claude for something you want your watch to do, like a new button shortcut or a helper app. It will show up here after the next WristLoad update.")
            .setPositiveButton("Got it", null)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Diagnostics.install(this)
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        onBackPressedDispatcher.addCallback(this, backToHome)
        b.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        // Home tiles
        b.tileInstall.setOnClickListener { showPage(Page.INSTALL) }
        b.tileApps.setOnClickListener { showPage(Page.APPS) }
        b.tilePc.setOnClickListener { showPage(Page.PC) }
        b.tileFaces.setOnClickListener { showPage(Page.FACES) }
        setupFaceEditor()
        for (empty in listOf(b.tileEmpty2, b.tileEmpty3)) empty.setOnClickListener { showEmptySlot() }

        b.toolbar.inflateMenu(R.menu.main)
        b.toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.checkUpdate -> vm.checkForUpdate(manual = true)
                R.id.manual -> showManualConnect()
                R.id.help -> showHelp()
                R.id.forget -> confirmForget()
                R.id.about -> showAbout()
                R.id.report -> showReport(null)
                R.id.watchSize -> showWatchSize()
            }
            true
        }

        // Watch
        b.pairBtn.setOnClickListener { showPair() }
        b.connectBtn.setOnClickListener {
            if (vm.conn.value is Conn.Connected) vm.disconnect() else vm.connect()
        }

        // Install queue
        b.sendPhoneAppBtn.setOnClickListener { showPhoneAppPicker() }
        b.addBtn.setOnClickListener {
            // */* so .apkm/.xapk/.apks bundles can be picked too; contents are checked after.
            pickApks.launch(arrayOf("*/*"))
        }
        b.installBtn.setOnClickListener { vm.installAll() }
        b.clearBtn.setOnClickListener { vm.clearFinished() }

        // Watch apps
        appsAdapter = WatchAppAdapter(onOpen = vm::launch, onUninstall = ::confirmUninstall)
        b.appsRecycler.layoutManager = LinearLayoutManager(this)
        b.appsRecycler.adapter = appsAdapter
        b.appsRecycler.itemAnimator = null
        b.refreshBtn.setOnClickListener { vm.refreshApps() }
        b.search.doAfterTextChanged { filter.value = it?.toString().orEmpty() }
        b.systemSwitch.isChecked = vm.showSystem.value
        b.systemSwitch.setOnCheckedChangeListener { _, on -> vm.setShowSystem(on) }

        // On this phone
        phoneAdapter = PhoneApkAdapter(onInstall = vm::installFromPhone)
        b.phoneRecycler.layoutManager = LinearLayoutManager(this)
        b.phoneRecycler.adapter = phoneAdapter
        b.phoneRecycler.itemAnimator = null
        b.phoneScanBtn.setOnClickListener { vm.scanPhone() }
        b.phoneGrantBtn.setOnClickListener { requestFilesAccess() }
        b.phoneAllSwitch.setOnCheckedChangeListener { _, on -> vm.setShowAllPhoneApks(on) }

        // Watch button → PC stream
        b.pcTestBtn.setOnClickListener { snack(PcStream.launch(this, fromWatch = false)) }

        // Updates
        b.updateBtn.setOnClickListener { onUpdateButton() }
        b.updateLater.setOnClickListener { vm.dismissUpdate() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { vm.conn.collect(::renderConn) }
                launch {
                    combine(vm.queue, vm.installing, vm.conn) { q, i, _ -> q to i }
                        .collect { (q, i) -> renderQueue(q, i) }
                }
                launch {
                    combine(vm.apps, vm.showSystem, filter, vm.conn) { a, s, f, _ -> Triple(a, s, f) }
                        .collect { (a, s, f) -> renderApps(a, s, f) }
                }
                launch {
                    combine(vm.phoneApks, vm.apps, vm.conn, vm.showAllPhoneApks) { p, a, c, all ->
                        PhoneView(p, a, c is Conn.Connected, all)
                    }.collect(::renderPhone)
                }
                launch { vm.phoneScanning.collect { b.phoneScanBtn.isEnabled = !it; b.phoneScanBtn.text = if (it) "Scanning…" else "Rescan" } }
                launch {
                    vm.appsLoading.collect {
                        b.refreshBtn.isEnabled = !it
                        b.refreshBtn.text = if (it) "Loading…" else "Refresh"
                    }
                }
                launch {
                    vm.iconProgress.collect {
                        b.iconProgress.visibility = if (it == null) View.GONE else View.VISIBLE
                        b.iconProgress.text = it
                    }
                }
                launch { vm.update.collect(::renderUpdate) }
                launch { combine(vm.apps, vm.conn) { _, _ -> }.collect { renderPcCard(); renderFaces() } }
                launch {
                    combine(vm.queue, vm.apps, vm.conn, vm.phoneApks) { _, _, _, _ -> }.collect { renderHomeTiles() }
                }
                launch { vm.needsUpdateSource.collect { showUpdateSource() } }
                launch { vm.messages.collect { Snackbar.make(b.root, it, Snackbar.LENGTH_LONG).show() } }
                launch { vm.abiProblems.collect { showAbiProblem(it) } }
            }
        }

        showPage(savedInstanceState?.getString("page")?.let { runCatching { Page.valueOf(it) }.getOrNull() } ?: Page.HOME, animate = false)

        if (savedInstanceState == null) {
            Diagnostics.takeCrash(this)?.let { showReport(it) }
            handleIncoming(intent)
            // Reconnect automatically to a previously paired watch.
            if (!vm.isPaired) showHelp()
        }
    }

    override fun onResume() {
        super.onResume()
        // Picks up newly downloaded APKs, and runs right after the user grants file access.
        vm.scanPhone()
        vm.checkForUpdate(manual = false)
        // If no .art file is chosen yet but exactly one is in Downloads, use it.
        if (PcStream.artFile(this) == null && hasFilesAccess()) {
            PcStream.artFilesInDownloads().singleOrNull()?.let { f ->
                runCatching { PcStream.saveArt(this, f) }.onSuccess { snack("Using ${f.name} for the watch button") }
            }
        }
        renderPcCard()
    }

    private data class Step(val title: String, val sub: String, val done: Boolean, val action: String?, val onAction: (() -> Unit)?)

    private fun pcSteps(): List<Step> {
        val streamer = PcStream.streamerName(this)
        val art = PcStream.artFile(this)
        val canBg = PcStream.canLaunchFromBackground(this)
        val connected = vm.conn.value is Conn.Connected
        val watchApp = vm.apps.value?.firstOrNull { it.pkg == packageName }
        val watchOk = watchApp != null && (watchApp.version.toLongOrNull() ?: 0) >= vm.bundledWatchVersion
        return listOf(
            Step(
                "Choose what to stream",
                when {
                    streamer == null -> "Install Artemis on this phone first"
                    art != null -> art.name.removeSuffix(".art")
                    else -> "In Artemis: open your PC, press and hold Desktop, tap Export Launcher File, save to Downloads"
                },
                art != null && streamer != null,
                if (art == null) "Choose" else "Change",
            ) { pickArt.launch(arrayOf("*/*")) },
            Step(
                "Let the watch open it",
                if (canBg) "Allowed" else "Turn on \"Display over other apps\"",
                canBg, if (canBg) null else "Allow",
            ) {
                if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                runCatching { startActivity(PcStream.overlaySettings(this)) }
            },
            Step(
                "Add it to your watch",
                when {
                    !connected -> "Connect to your watch first"
                    watchApp == null -> "Installs a small app on the watch"
                    !watchOk -> "An update is ready for the watch app"
                    else -> "Installed"
                },
                watchOk,
                if (watchOk) null else if (watchApp == null) "Install" else "Update",
            ) { if (connected) { vm.installWatchCompanion(); showPage(Page.INSTALL) } else vm.connect() },
            Step(
                "Set the button",
                "On the watch: Settings → Buttons and gestures → Double press → PC Stream. (Older watches: Advanced features → Customize keys.)",
                PcStream.lastTrigger(this) > 0, null, null,
            ),
        )
    }

    // ---------- Watch faces ----------

    private var editorSlot = 1
    private var editorSource: android.graphics.Bitmap? = null
    private var pickingForEditor = false // true: "Change picture" inside the editor
    private var editorThemeId = "p0"
    private var editorThemes: List<FaceMaker.NamedTheme> = emptyList()
    private var editorAttempt = 0         // "Design it for me" taps on this picture (each tries another look)
    private var applyingSpec = false      // setting the controls in code: don't redraw for every one

    private val pickPicture = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            snack("Opening picture…")
            val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                try { Result.success(FaceMaker.limit(FaceMaker.loadUpright(this@MainActivity, uri))) }
                catch (t: Throwable) { Result.failure(t) } // includes running out of memory on huge pictures
            }
            val src = loaded.getOrElse {
                Diagnostics.note("open picture failed: ${Diagnostics.stack(it)}")
                return@launch snack("Couldn't open that picture (${it.javaClass.simpleName}). Menu → Report a problem has details.")
            }
            // A new picture gets designed right away; the user can change anything after.
            val base = if (pickingForEditor && page == Page.EDITOR) editorSpec() else FaceSpec(editorSlot)
            val designed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching { FaceDesigner.design(src, base) }.getOrDefault(base)
            }
            openEditor(editorSlot, src, designed)
            editorAttempt = 1
            b.editorAuto.text = "Try another design"
            snack("Designed for this picture. Change anything you like, or tap Try another design.")
        }
    }

    private fun pickFacePicture(forEditor: Boolean) {
        pickingForEditor = forEditor
        pickPicture.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    private fun madeSlots() = (1..FaceMaker.SLOTS).filter { FaceMaker.thumbFile(this, it).exists() }

    /** Tapping My Face N: edit it if it exists, otherwise pick a picture for it. */
    private fun onFaceSlot(slot: Int) {
        editorSlot = slot
        val src = FaceMaker.savedSource(this, slot)
        val spec = FaceMaker.savedSpec(this, slot)
        if (src != null && spec != null) openEditor(slot, src, spec) else pickFacePicture(forEditor = false)
    }

    private fun openEditor(slot: Int, source: android.graphics.Bitmap, spec: FaceSpec) {
        editorSlot = slot; editorSource = source; editorAttempt = 0
        b.cropView.source = source
        b.editorAuto.text = "Design it for me"
        applySpec(spec)
        showPage(Page.EDITOR)
        b.toolbar.title = "My Face $slot"
    }

    /** Puts [spec]'s choices into the controls, then redraws once. */
    private fun applySpec(spec: FaceSpec) {
        applyingSpec = true
        b.cropView.crop = spec.crop
        editorThemeId = when (spec.themeId) { "photo" -> "p0"; else -> spec.themeId }
        b.layoutToggle.check(if (spec.layout == "top") b.layoutTop.id else b.layoutBottom.id)
        partChips().forEach { (part, chip) -> chip.isChecked = part in spec.show }
        b.fontGroup.check(when (spec.font) { "classic" -> b.fontClassic.id; "bold" -> b.fontBold.id; else -> b.fontModern.id })
        b.sizeToggle.check(when (spec.size) { "s" -> b.sizeS.id; "l" -> b.sizeL.id; else -> b.sizeM.id })
        b.shadeToggle.check(when (spec.shade) { "none" -> b.shadeNone.id; "strong" -> b.shadeStrong.id; else -> b.shadeSoft.id })
        b.ringsToggle.check(if (spec.rings == "bold") b.ringsBold.id else b.ringsThin.id)
        applyingSpec = false
        refreshEditor(recolor = true)
    }

    private fun partChips() = listOf(
        FaceParts.DATE to b.partDate, FaceParts.WATCH to b.partWatch, FaceParts.PHONE to b.partPhone,
        FaceParts.HEART to b.partHeart, FaceParts.STEPS to b.partSteps,
    )

    private fun editorSpec() = FaceSpec(
        slot = editorSlot,
        crop = b.cropView.crop,
        themeId = editorThemeId,
        layout = if (b.layoutToggle.checkedButtonId == b.layoutTop.id) "top" else "bottom",
        show = partChips().filter { it.second.isChecked }.map { it.first }.toSet(),
        font = when (b.fontGroup.checkedChipId) { b.fontClassic.id -> "classic"; b.fontBold.id -> "bold"; else -> "modern" },
        size = when (b.sizeToggle.checkedButtonId) { b.sizeS.id -> "s"; b.sizeL.id -> "l"; else -> "m" },
        shade = when (b.shadeToggle.checkedButtonId) { b.shadeNone.id -> "none"; b.shadeStrong.id -> "strong"; else -> "soft" },
        rings = if (b.ringsToggle.checkedButtonId == b.ringsBold.id) "bold" else "thin",
    )

    private fun editorTheme(spec: FaceSpec, bg: android.graphics.Bitmap): FaceTheme =
        editorThemes.firstOrNull { it.id == spec.themeId }?.theme ?: FaceMaker.themeFor(spec, bg)

    /** The picture's themes as tappable circles: each shows its ring colors around its clock color. */
    private fun renderThemeRow() {
        b.themeRow.removeAllViews()
        val d = resources.displayMetrics.density
        val primary = MaterialColors.getColor(b.root, com.google.android.material.R.attr.colorPrimary)
        for (t in editorThemes) {
            val selected = t.id == editorThemeId
            val item = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                layoutParams = android.widget.LinearLayout.LayoutParams((64 * d).toInt(), android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = (6 * d).toInt() }
                isClickable = true; isFocusable = true
                contentDescription = "${t.name} colors" + if (selected) ", selected" else ""
                setOnClickListener { editorThemeId = t.id; refreshEditor() }
            }
            item.addView(android.widget.ImageView(this).apply {
                val size = (52 * d).toInt()
                layoutParams = android.widget.LinearLayout.LayoutParams(size, size)
                setImageBitmap(themeSwatch(t.theme, size, selected, primary))
            })
            item.addView(android.widget.TextView(this).apply {
                text = t.name
                textSize = 13f
                setPadding(0, (4 * d).toInt(), 0, 0)
                setTypeface(typeface, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setTextColor(if (selected) primary else MaterialColors.getColor(b.root, android.R.attr.textColorSecondary))
            })
            b.themeRow.addView(item)
        }
    }

    private fun themeSwatch(t: FaceTheme, size: Int, selected: Boolean, primary: Int): android.graphics.Bitmap {
        val out = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        val s = size.toFloat(); val d = resources.displayMetrics.density
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFF1C1C1E.toInt(); c.drawCircle(s / 2, s / 2, s / 2 - 3 * d, p)
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 5 * d; p.strokeCap = android.graphics.Paint.Cap.ROUND
        val r = android.graphics.RectF(9 * d, 9 * d, s - 9 * d, s - 9 * d)
        p.color = t.accent; c.drawArc(r, 115f, 130f, false, p)
        p.color = t.phone; c.drawArc(r, -65f, 130f, false, p)
        p.style = android.graphics.Paint.Style.FILL; p.color = t.time; c.drawCircle(s / 2, s / 2, 6 * d, p)
        if (selected) {
            p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 2.5f * d; p.color = primary
            c.drawCircle(s / 2, s / 2, s / 2 - 1.5f * d, p)
        }
        return out
    }

    /** Redraws the face over the picture. [recolor]: the picture or crop changed, so remake its themes. */
    private fun refreshEditor(recolor: Boolean = false) {
        if (applyingSpec) return
        val src = editorSource ?: return
        val spec = editorSpec()
        val bg = FaceMaker.cropSquare(src, spec.crop)
        if (recolor || editorThemes.isEmpty()) editorThemes = FaceMaker.themesFrom(bg)
        if (editorThemes.none { it.id == editorThemeId } && editorThemeId != "jade") editorThemeId = "p0"
        val theme = editorTheme(spec, bg)
        renderThemeRow()
        // Drawn at the preview's real pixel size so the text is sharp on the phone too.
        val px = b.cropView.width.takeIf { it > 0 } ?: (300 * resources.displayMetrics.density).toInt()
        b.cropView.overlay = FaceMaker.chrome(this, theme, spec, px = px)
        b.editorSave.text = if (editorSlot in madeSlots()) "Save and update My Face $editorSlot" else "Save and put on my watch"
    }

    /** "Design it for me": first tap = best guess for this picture, each further tap tries another look. */
    private fun autoDesign() {
        val src = editorSource ?: return
        val base = editorSpec()
        val attempt = editorAttempt++
        b.editorAuto.isEnabled = false
        lifecycleScope.launch {
            val designed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching { FaceDesigner.design(src, base, attempt) }
            }
            b.editorAuto.isEnabled = true
            designed.onSuccess { applySpec(it); b.editorAuto.text = "Try another design" }
                .onFailure { Diagnostics.note("auto design failed: ${Diagnostics.stack(it)}"); snack("Couldn't design this one. Try another picture.") }
        }
    }

    private fun saveEditor() {
        val src = editorSource ?: return
        val spec = editorSpec()
        val px = vm.watchFacePx
        b.editorSave.isEnabled = false
        lifecycleScope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching {
                    val bg = FaceMaker.cropSquare(src, spec.crop)
                    val theme = editorTheme(spec, bg)
                    FaceMaker.saveSlot(this@MainActivity, spec, src, FaceMaker.preview(this@MainActivity, bg, theme, spec))
                    Diagnostics.note("build My Face ${spec.slot} at ${px}px, theme ${spec.themeId}, ${spec.font}/${spec.size}, time ${spec.layout}")
                    FaceMaker.build(this@MainActivity, spec, src, theme, px)
                }
            }
            b.editorSave.isEnabled = true
            result.onSuccess { apk ->
                if (vm.conn.value is Conn.Connected) {
                    vm.installMadeFace(apk, "My Face ${spec.slot}")
                    showPage(Page.INSTALL)
                } else {
                    showPage(Page.FACES)
                    snack("Saved. Connect to your watch, then open My Face ${spec.slot} and tap Save again to send it.")
                }
            }.onFailure {
                Diagnostics.note("make face failed: ${Diagnostics.stack(it)}")
                snack("Couldn't make the face. Menu → Report a problem has details.")
            }
        }
    }

    private fun setupFaceEditor() {
        b.faceSlot1.setOnClickListener { onFaceSlot(1) }
        b.faceSlot2.setOnClickListener { onFaceSlot(2) }
        b.faceSlot3.setOnClickListener { onFaceSlot(3) }
        b.cropView.onCropChanged = { refreshEditor(recolor = true) }
        b.fontGroup.setOnCheckedStateChangeListener { _, _ -> refreshEditor() }
        for (t in listOf(b.sizeToggle, b.shadeToggle, b.ringsToggle, b.layoutToggle)) t.addOnButtonCheckedListener { _, _, checked -> if (checked) refreshEditor() }
        // Each clock choice is shown in its own font
        // (size first: setting a chip's text size re-applies its default font)
        for ((chip, font) in listOf(b.fontModern to R.font.poppins_semibold, b.fontClassic to R.font.dmserif, b.fontBold to R.font.bebas)) {
            chip.textSize = 20f
            chip.typeface = androidx.core.content.res.ResourcesCompat.getFont(this, font)
        }
        b.editorChangePic.setOnClickListener { pickFacePicture(forEditor = true) }
        b.editorAuto.setOnClickListener { autoDesign() }
        b.editorMoreBtn.setOnClickListener {
            val open = b.editorMore.visibility != View.VISIBLE
            b.editorMore.visibility = if (open) View.VISIBLE else View.GONE
            b.editorMoreBtn.text = if (open) "Fewer options" else "More options"
            b.editorMoreBtn.setIconResource(if (open) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down)
        }
        partChips().forEach { (_, chip) -> chip.setOnCheckedChangeListener { _, _ -> refreshEditor() } }
        b.editorSave.setOnClickListener { saveEditor() }
    }

    private fun renderFaces() {
        val connected = vm.conn.value is Conn.Connected
        val apps = vm.apps.value
        val helper = apps?.firstOrNull { it.pkg == packageName }
        val helperOk = helper != null && (helper.version.toLongOrNull() ?: 0) >= vm.bundledWatchVersion
        val installed = (1..FaceMaker.SLOTS).filter { slot -> apps?.any { it.pkg == FaceMaker.packageOf(slot) } == true }

        val thumbs = listOf(b.faceSlotThumb1, b.faceSlotThumb2, b.faceSlotThumb3)
        val subs = listOf(b.faceSlotSub1, b.faceSlotSub2, b.faceSlotSub3)
        for (slot in 1..FaceMaker.SLOTS) {
            val thumb = FaceMaker.thumbFile(this, slot)
            val iv = thumbs[slot - 1]
            if (thumb.exists()) {
                iv.setImageBitmap(android.graphics.BitmapFactory.decodeFile(thumb.path))
                iv.imageTintList = null; iv.background = null; iv.setPadding(0, 0, 0, 0)
                subs[slot - 1].text = if (slot in installed) "On watch · Edit" else "Edit"
            } else {
                // Dashed circle with a + in the middle
                iv.setImageResource(R.drawable.ic_add)
                iv.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.tile_empty_stroke))
                iv.setBackgroundResource(R.drawable.face_slot_empty)
                val pad = (24 * resources.displayMetrics.density).toInt(); iv.setPadding(pad, pad, pad, pad)
                subs[slot - 1].text = "Empty · Make"
            }
        }

        // Only what needs doing: the helper (for phone battery) if it's missing, and a way to get help.
        val steps = listOfNotNull(
            if (connected && !helperOk) Step(
                "Update the watch helper", "Lets your faces show your phone's battery",
                false, if (helper == null) "Install" else "Update",
            ) { vm.installWatchCompanion(); showPage(Page.INSTALL) } else null,
            Step(
                "Face not showing?", "Send a problem report to Claude",
                false, "Report",
            ) { showReport(null) },
        )
        b.faceSteps.removeAllViews()
        steps.forEachIndexed { i, st ->
            val row = ItemStepBinding.inflate(layoutInflater, b.faceSteps, false)
            row.num.text = if (st.action == "Report") "?" else "${i + 1}"
            row.num.visibility = if (st.done) View.GONE else View.VISIBLE
            row.check.visibility = if (st.done) View.VISIBLE else View.GONE
            row.title.text = st.title
            row.sub.text = st.sub
            row.action.visibility = if (st.action != null) View.VISIBLE else View.GONE
            row.action.text = st.action
            row.action.setOnClickListener { st.onAction?.invoke() }
            b.faceSteps.addView(row.root)
        }
    }

    private fun renderPcCard() {
        val steps = pcSteps()
        b.pcSteps.removeAllViews()
        steps.forEachIndexed { i, s ->
            val row = ItemStepBinding.inflate(layoutInflater, b.pcSteps, false)
            row.num.text = "${i + 1}"
            row.num.visibility = if (s.done) View.GONE else View.VISIBLE
            row.check.visibility = if (s.done) View.VISIBLE else View.GONE
            row.title.text = s.title
            row.sub.text = s.sub
            row.action.visibility = if (s.action != null) View.VISIBLE else View.GONE
            row.action.text = s.action
            row.action.setOnClickListener { s.onAction?.invoke() }
            b.pcSteps.addView(row.root)
        }
        val ready = steps[0].done
        b.pcTestBtn.isEnabled = ready
        val last = PcStream.lastTrigger(this)
        b.pcHint.text = buildString {
            append("Tip: you can also add the PC Stream tile on your watch. Your PC needs to be on, with Apollo or Sunshine running.")
            if (last > 0) append("\n\nLast started " + android.text.format.DateUtils.getRelativeTimeSpanString(last))
        }
        renderHomeTiles()
    }


    override fun onStart() {
        super.onStart()
        vm.setForeground(true)
    }

    override fun onStop() {
        super.onStop()
        vm.setForeground(false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleIncoming(intent: Intent?) {
        intent ?: return
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val u = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_STREAM)
                u?.let(uris::add)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                list?.let(uris::addAll)
            }
            Intent.ACTION_VIEW -> intent.data?.let(uris::add)
        }
        routeIncoming(uris)
    }

    // ---------- Rendering ----------

    private fun renderConn(c: Conn) {
        val (title, sub, color) = when (c) {
            is Conn.Connected -> Triple(c.model, "Connected", R.color.ok)
            is Conn.Busy -> Triple("Working…", c.what, R.color.busy)
            Conn.Disconnected -> Triple(
                "Not connected",
                if (vm.isPaired) "Paired with ${vm.savedHost ?: "watch"} · tap Connect" else "Tap Pair to set up your watch",
                R.color.off
            )
        }
        b.statusTitle.text = title
        b.statusSub.text = sub
        b.statusDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, color))
        b.busyBar.visibility = if (c is Conn.Busy) View.VISIBLE else View.GONE
        b.connectBtn.text = if (c is Conn.Connected) "Disconnect" else "Connect"
        b.connectBtn.isEnabled = c !is Conn.Busy
        b.pairBtn.isEnabled = c !is Conn.Busy
        // Pair only matters before the first connection; once connected, keep the card simple.
        b.pairBtn.visibility = if (c is Conn.Connected) View.GONE else View.VISIBLE
        b.pairBtn.text = if (vm.isPaired) "Pair again" else "Pair watch"
        b.connectBtn.visibility = if (!vm.isPaired && c is Conn.Disconnected) View.GONE else View.VISIBLE
        b.refreshBtn.visibility = if (c is Conn.Connected) View.VISIBLE else View.GONE
    }

    private fun renderQueue(items: List<QueueItem>, installing: Boolean) {
        b.queueList.removeAllViews()
        b.queueEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        val inf = LayoutInflater.from(this)
        for (item in items) {
            val row = ItemQueueBinding.inflate(inf, b.queueList, false)
            row.name.text = item.meta?.label ?: item.name
            IconCache.show(row.icon, item.meta?.icon)
            val ver = (item.meta?.versionName?.let { "v$it · " } ?: "") +
                (item.parts?.let { "bundle of ${it.size} · " } ?: "")
            val (text, color) = when (val s = item.status) {
                ItemStatus.Waiting -> "Ready · $ver${sizeOf(item)}" to R.color.off
                is ItemStatus.Installing ->
                    (if (s.progress < 0) "Waiting for the watch…" else "Sending to watch… ${(s.progress * 100).toInt()}%") to R.color.busy
                ItemStatus.Done -> "Installed ✓" to R.color.ok
                is ItemStatus.Failed -> "Failed: ${s.reason}" to R.color.bad
            }
            row.status.text = text
            row.status.setTextColor(ContextCompat.getColor(this, color))
            val s = item.status
            if (s is ItemStatus.Installing) {
                row.progress.visibility = View.VISIBLE
                if (s.progress < 0) row.progress.isIndeterminate = true
                else row.progress.setProgressCompat((s.progress * 1000).toInt(), false)
            }
            row.remove.isEnabled = s !is ItemStatus.Installing
            row.remove.setOnClickListener { vm.remove(item) }
            b.queueList.addView(row.root)
        }
        val pending = items.count { it.status is ItemStatus.Waiting || it.status is ItemStatus.Failed }
        b.installBtn.text = if (pending > 1) "Install $pending on watch" else "Install on watch"
        b.installBtn.visibility = if (pending > 0) View.VISIBLE else View.GONE
        b.installBtn.isEnabled = !installing && vm.conn.value is Conn.Connected
        b.clearBtn.visibility = if (items.any { it.status is ItemStatus.Done }) View.VISIBLE else View.GONE
    }

    private fun renderApps(apps: List<WatchApp>?, showSystem: Boolean, query: String) {
        val connected = vm.conn.value is Conn.Connected
        if (apps == null || !connected) {
            appsAdapter.submitList(emptyList())
            b.searchLayout.visibility = View.GONE
            b.systemSwitch.visibility = View.GONE
            b.appsTitle.text = "Apps on watch"
            b.appsEmpty.visibility = View.VISIBLE
            b.appsEmpty.text = if (connected) "Loading…" else "Connect to see the apps on your watch."
            return
        }
        b.systemSwitch.visibility = View.VISIBLE
        val visible = apps.filter { showSystem || !it.system }
        val userCount = apps.count { !it.system }
        b.appsTitle.text = if (showSystem) "Apps on watch (${visible.size})" else "Your watch apps ($userCount)"
        b.searchLayout.visibility = if (visible.size > 6) View.VISIBLE else View.GONE
        val q = query.trim()
        val shown = visible.filter {
            q.isEmpty() || it.pkg.contains(q, true) || (it.label?.contains(q, true) == true)
        }
        appsAdapter.submitList(shown)
        b.appsEmpty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        b.appsEmpty.text = when {
            visible.isEmpty() -> "You haven't installed any apps on the watch yet."
            else -> "No matches."
        }
    }

    private data class PhoneView(val apks: List<PhoneApk>?, val watchApps: List<WatchApp>?, val connected: Boolean, val showAll: Boolean)

    private fun renderPhone(v: PhoneView) {
        val hasAccess = hasFilesAccess()
        b.phoneGrantBtn.visibility = if (hasAccess) View.GONE else View.VISIBLE
        b.phoneScanBtn.visibility = if (hasAccess) View.VISIBLE else View.GONE
        if (!hasAccess) {
            b.phoneEmpty.visibility = View.VISIBLE
            b.phoneEmpty.text = "See the app files you've downloaded and install them with one tap."
            b.phoneAllSwitch.visibility = View.GONE
            phoneAdapter.submitList(emptyList())
            return
        }
        val all = v.apks.orEmpty()
        val watchOnes = all.filter { it.meta.isWatchApp }
        val shown = if (v.showAll) all else watchOnes
        val hidden = all.size - watchOnes.size
        b.phoneAllSwitch.visibility = if (hidden > 0) View.VISIBLE else View.GONE
        b.phoneAllSwitch.text = "Show phone-only APKs too ($hidden)"
        b.phoneTitle.text = if (shown.isEmpty()) "On this phone" else "On this phone (${shown.size})"
        b.phoneEmpty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        b.phoneEmpty.text = when {
            v.apks == null -> "Scanning Downloads…"
            all.isEmpty() -> "No APKs in Downloads. Download a watch app's APK and it'll show up here."
            else -> "No watch APKs in Downloads."
        }
        val versions = v.watchApps?.associate { it.pkg to it.version.toLongOrNull() }
        phoneAdapter.submitList(shown.map { apk ->
            PhoneApkAdapter.Row(apk, versions?.get(apk.meta.pkg), v.connected)
        })
    }

    private fun renderUpdate(s: UpdateState) {
        b.updateCard.visibility = if (s is UpdateState.None) View.GONE else View.VISIBLE
        when (s) {
            UpdateState.None -> Unit
            is UpdateState.Available -> {
                b.updateTitle.text = "Update available: v${s.info.version}"
                b.updateNotes.text = s.info.notes.ifBlank { "Bug fixes and improvements." }
                b.updateProgress.visibility = View.GONE
                b.updateBtn.text = "Update"
                b.updateBtn.isEnabled = true
                b.updateLater.visibility = View.VISIBLE
            }
            is UpdateState.Downloading -> {
                b.updateTitle.text = "Downloading v${s.info.version}… ${(s.progress * 100).toInt()}%"
                b.updateProgress.visibility = View.VISIBLE
                b.updateProgress.setProgressCompat((s.progress * 1000).toInt(), false)
                b.updateBtn.isEnabled = false
                b.updateLater.visibility = View.GONE
            }
            is UpdateState.Ready -> {
                b.updateTitle.text = "v${s.info.version} is ready"
                b.updateProgress.visibility = View.GONE
                b.updateBtn.text = "Install update"
                b.updateBtn.isEnabled = true
                b.updateLater.visibility = View.VISIBLE
            }
        }
    }

    private fun onUpdateButton() {
        when (val s = vm.update.value) {
            is UpdateState.Available -> vm.downloadUpdate()
            is UpdateState.Ready -> {
                if (!vm.updater.canInstall()) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle("One-time permission")
                        .setMessage("To update itself, WristLoad needs \"Install unknown apps\". Turn it on in the next screen, then come back and tap Install update.")
                        .setPositiveButton("Open settings") { _, _ -> startActivity(vm.updater.permissionIntent()) }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    startActivity(vm.updater.installIntent(s.apk))
                }
            }
            else -> Unit
        }
    }

    // ---------- Dialogs ----------

    private fun requestFilesAccess() {
        runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
        }.onFailure {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun confirmUninstall(app: WatchApp) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Uninstall ${app.label ?: prettyName(app.pkg)}?")
            .setMessage("This removes it from your watch.\n\n${app.pkg}")
            .setPositiveButton("Uninstall") { _, _ -> vm.uninstall(app) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPair() {
        val d = DialogPairBinding.inflate(layoutInflater)
        MaterialAlertDialogBuilder(this)
            .setTitle("Pair your watch")
            .setView(d.root)
            .setPositiveButton("Pair") { _, _ ->
                val code = d.code.text?.toString().orEmpty()
                if (code.length != 6) { snack("The pairing code is 6 digits"); return@setPositiveButton }
                val ip = d.ip.text?.toString()?.trim().orEmpty()
                val port = d.port.text?.toString()?.toIntOrNull()
                val manual = if (ip.isNotEmpty() && port != null) Endpoint(ip, port) else null
                vm.pairAuto(code, manual)
            }
            .setNegativeButton("Cancel", null)
            .show()
        d.code.requestFocus()
    }

    private fun showManualConnect() {
        val d = DialogManualBinding.inflate(layoutInflater)
        vm.savedHost?.let { d.endpoint.setText("$it:") }
        MaterialAlertDialogBuilder(this)
            .setTitle("Connect with IP:port")
            .setView(d.root)
            .setPositiveButton("Connect") { _, _ ->
                val txt = d.endpoint.text?.toString()?.trim().orEmpty()
                val host = txt.substringBefore(':')
                val port = txt.substringAfter(':', "").toIntOrNull()
                if (host.isEmpty() || port == null) snack("Enter it like 192.168.1.42:37115")
                else {
                    if (vm.conn.value is Conn.Connected) vm.disconnect()
                    vm.connect(Endpoint(host, port))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHelp() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Set up (one time)")
            .setMessage(
                "1. On the watch: Settings → About watch → Software info → tap Software version until developer mode turns on.\n\n" +
                    "2. Settings → Developer options → turn on ADB debugging and Wireless debugging. Also turn on \"Turn off automatic Wi-Fi\" so the watch stays on Wi-Fi.\n\n" +
                    "3. Make sure the watch and phone are on the same Wi-Fi.\n\n" +
                    "4. On the watch, tap Wireless debugging → Pair new device, then tap Pair here and type the code.\n\n" +
                    "After that, just open WristLoad with Wireless debugging on and it reconnects by itself. " +
                    "Tip: turn Wireless debugging off when you're done — it uses battery."
            )
            .setPositiveButton("Got it", null)
            .show()
    }

    /** Shrinks everything on the watch so phone apps (like YouTube) fit more inside the round screen. */
    private fun showWatchSize() {
        lifecycleScope.launch {
            val current = vm.watchSize() ?: return@launch snack("Connect to your watch first")
            var pick = current
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Watch screen size")
                .setSingleChoiceItems(arrayOf("Normal", "Smaller — phone apps fit better", "Smallest — most of a phone app fits"), current) { _, i -> pick = i }
                .setMessage(null)
                .setPositiveButton("Apply") { _, _ -> if (pick != current) vm.setWatchSize(pick) }
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Why?") { _, _ ->
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("Fitting phone apps on the watch")
                        .setMessage("Phone apps like YouTube are drawn for a big rectangle, so on the round watch they look zoomed in and the corners get cut off. " +
                            "Smaller and Smallest shrink everything on the watch so more of the app fits.\n\n" +
                            "This changes the whole watch, including the clock and menus. Set it back to Normal here any time.")
                        .setPositiveButton("OK", null).show()
                }
                .show()
        }
    }

    /** Explains a processor mismatch and points to the version that will run. */
    private fun showAbiProblem(p: MainViewModel.AbiProblem) {
        val need = p.watchAbis.firstOrNull() ?: "armeabi-v7a"
        val has = p.appAbis.joinToString(" / ") { PhoneApps.abiName(it) }
        val app = p.label.replace(Regex("(?i)\\s*revanced\\s*"), " ").trim().ifEmpty { p.label }
        MaterialAlertDialogBuilder(this)
            .setTitle("${p.label} won't run on your watch")
            .setMessage(
                "Your watch's processor runs ${PhoneApps.abiName(need)} apps. The ${p.label} on your phone is the $has version, " +
                "so the watch can't run it — this can't be bypassed.\n\n" +
                "Get the version that fits:\n" +
                "1. Tap Find it below and open $app.\n" +
                "2. Pick a version, then the variant marked \"$need\" (choose nodpi if offered) and download it.\n" +
                "3. Back in WristLoad, turn on \"Show phone-only apps too\" under In your Downloads, then tap Install on it.\n\n" +
                "Using ReVanced? Patch that downloaded file in ReVanced Manager, export it, then install the exported file."
            )
            .setPositiveButton("Find it") { _, _ ->
                val q = android.net.Uri.encode(app)
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.apkmirror.com/?post_type=app_release&searchtype=apk&s=$q"))) }
            }
            .setNegativeButton("OK", null)
            .show()
    }

    /** Searchable list of apps installed on this phone; tapping one sends it to the watch. */
    private fun showPhoneAppPicker() {
        lifecycleScope.launch {
            val apps = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PhoneApps.list(this@MainActivity) }
            if (apps.isEmpty()) return@launch snack("Couldn't find any apps on this phone")
            val d = resources.displayMetrics.density
            val pad = (20 * d).toInt()
            val search = com.google.android.material.textfield.TextInputEditText(this@MainActivity).apply {
                hint = "Search your apps"; setSingleLine()
            }
            val searchBox = com.google.android.material.textfield.TextInputLayout(this@MainActivity).apply {
                setPadding(pad, 0, pad, 0); addView(search)
            }
            var shown = apps
            val adapter = object : android.widget.BaseAdapter() {
                override fun getCount() = shown.size
                override fun getItem(i: Int) = shown[i]
                override fun getItemId(i: Int) = i.toLong()
                override fun getView(i: Int, convert: View?, parent: android.view.ViewGroup): View {
                    val app = shown[i]
                    val row = (convert as? android.widget.LinearLayout) ?: android.widget.LinearLayout(this@MainActivity).apply {
                        orientation = android.widget.LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(pad, (10 * d).toInt(), pad, (10 * d).toInt())
                        addView(android.widget.ImageView(context).apply {
                            layoutParams = android.widget.LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { marginEnd = (14 * d).toInt() }
                        })
                        addView(android.widget.LinearLayout(context).apply {
                            orientation = android.widget.LinearLayout.VERTICAL
                            addView(android.widget.TextView(context).apply { textSize = 16f })
                            addView(android.widget.TextView(context).apply { textSize = 12f; alpha = 0.7f })
                        })
                    }
                    (row.getChildAt(0) as android.widget.ImageView).setImageDrawable(PhoneApps.icon(this@MainActivity, app.pkg))
                    val texts = row.getChildAt(1) as android.widget.LinearLayout
                    (texts.getChildAt(0) as android.widget.TextView).text = app.label
                    (texts.getChildAt(1) as android.widget.TextView).text =
                        listOf(app.version.takeIf { it.isNotBlank() }?.let { "v$it" }, PhoneApps.sizeText(app.bytes)).filterNotNull().joinToString(" · ")
                    return row
                }
            }
            val list = android.widget.ListView(this@MainActivity).apply {
                this.adapter = adapter
                layoutParams = android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, (420 * d).toInt())
            }
            search.doAfterTextChanged { q ->
                val t = q?.toString()?.trim().orEmpty().lowercase()
                shown = if (t.isEmpty()) apps else apps.filter { t in it.label.lowercase() || t in it.pkg.lowercase() }
                adapter.notifyDataSetChanged()
            }
            val content = android.widget.LinearLayout(this@MainActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL; addView(searchBox); addView(list)
            }
            val dialog = MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("Send an app to your watch")
                .setMessage("Phone apps aren't made for a small round screen, so some may look cramped or not open.")
                .setView(content)
                .setNegativeButton("Cancel", null)
                .show()
            list.setOnItemClickListener { _, _, i, _ ->
                val app = shown[i]
                dialog.dismiss()
                vm.sendInstalledApp(app)
            }
        }
    }

    /** Collects what went wrong (crash, recent errors, watch face log) for the user to copy and send. */
    private fun showReport(crash: String?) {
        lifecycleScope.launch {
            val watch = vm.watchFaceLog()
            val text = buildString {
                appendLine(Diagnostics.header())
                if (crash != null) { appendLine("--- crash ---"); appendLine(crash.take(4000)) }
                appendLine("--- recent ---"); appendLine(Diagnostics.recent().takeLast(3000))
                appendLine(watch.take(9000))
            }
            val view = android.widget.TextView(this@MainActivity).apply {
                this.text = text; textSize = 11f; setTextIsSelectable(true)
                typeface = android.graphics.Typeface.MONOSPACE
                val p = (20 * resources.displayMetrics.density).toInt(); setPadding(p, p / 2, p, 0)
            }
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle(if (crash != null) "WristLoad closed unexpectedly" else "Problem report")
                .setMessage("Tap Copy, then paste it to Claude so it can fix the problem.")
                .setView(android.widget.ScrollView(this@MainActivity).apply { addView(view) })
                .setPositiveButton("Copy") { _, _ ->
                    val cm = getSystemService(android.content.ClipboardManager::class.java)
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("WristLoad report", text))
                    snack("Copied. Paste it into your chat with Claude.")
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun showAbout() {
        val src = if (vm.updater.enabled) "github.com/${vm.updater.repo}" else "not set up"
        MaterialAlertDialogBuilder(this)
            .setTitle("WristLoad ${BuildConfig.VERSION_NAME}")
            .setMessage("Installs and manages apps on your Galaxy Watch over Wi-Fi.\n\nUpdates come from: $src")
            .setPositiveButton("OK", null)
            .setNeutralButton("Change update source") { _, _ -> showUpdateSource() }
            .show()
    }

    private fun showUpdateSource() {
        val input = com.google.android.material.textfield.TextInputEditText(this).apply {
            hint = "GitHub username"
            setSingleLine()
            setText(vm.updater.repo.substringBefore('/'))
        }
        val box = android.widget.FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Where do updates come from?")
            .setMessage("Enter the GitHub username where WristLoad updates are published (Claude will tell you this).")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val v = input.text?.toString().orEmpty()
                if (v.isNotBlank()) vm.setUpdateSource(v)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmForget() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Forget watch?")
            .setMessage("You'll need to pair again next time.")
            .setPositiveButton("Forget") { _, _ -> vm.forgetWatch() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Helpers ----------

    private fun snack(msg: String) = Snackbar.make(b.root, msg, Snackbar.LENGTH_LONG).show()

    private fun sizeOf(item: QueueItem): String {
        val bytes = item.file.length().toDouble()
        return if (bytes > 1_048_576) "%.1f MB".format(bytes / 1_048_576) else "%.0f KB".format(bytes / 1024)
    }
}
