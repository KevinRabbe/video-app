package dev.kevinrabbe.videoapp

import android.content.Intent
import android.provider.DocumentsContract
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.Executors

/** Poll frequently only while a transfer needs progress updates. */
object DownloadPollPolicy {
    const val ACTIVE_DELAY_MS = 1_500L
    const val IDLE_DELAY_MS = 15_000L

    fun interval(states: List<DownloadState>): Long =
        if (states.any { it == DownloadState.QUEUED || it == DownloadState.RUNNING ||
                it == DownloadState.PAUSED || it == DownloadState.COMPLETE }) {
            ACTIVE_DELAY_MS
        } else IDLE_DELAY_MS
}

class MainActivity : ComponentActivity() {
    private val store by lazy { LibraryStore(applicationContext) }
    private val imports = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val finalizing = mutableSetOf<Long>()
    private var lastDownloadRowsKey: String? = null
    private var lastRenderedVideoIds: Set<String> = emptySet()
    private var libraryRequestGeneration = 0L
    private var downloadQueue: DownloadQueue? = null
    private var downloadsVisible = false
    private lateinit var list: LinearLayout
    private lateinit var downloadList: LinearLayout
    private lateinit var status: TextView
    private lateinit var importButton: Button
    private lateinit var saveUrlButton: Button
    private lateinit var wifiOnlyCheckbox: CheckBox
    private lateinit var urlInput: EditText
    private lateinit var videoSourcesButton: Button
    private lateinit var queueSettingsButton: Button
    private lateinit var storageSummary: TextView
    private var videoBeingExported: StoredVideo? = null
    private val downloadPrefs by lazy { getSharedPreferences("download_settings", MODE_PRIVATE) }
    private val pageResolver by lazy { MediaPageResolver() }
    private val refreshDownloads = object : Runnable {
        override fun run() {
            if (!downloadsVisible || isFinishing || isDestroyed) return
            requestDownloadsRefresh()
        }
    }

    private fun scheduleDownloadsRefresh(delayMs: Long) {
        handler.removeCallbacks(refreshDownloads)
        if (downloadsVisible && !isFinishing && !isDestroyed) {
            handler.postDelayed(refreshDownloads, delayMs)
        }
    }

    private val selectVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importButton.isEnabled = false
            status.text = "Importing video…"
            imports.execute {
                val result = runCatching { store.importFile(uri) }
                runOnUiThread {
                    importButton.isEnabled = true
                    status.text = result.fold(
                        onSuccess = { "Saved offline: " + it.name },
                        onFailure = { "Import failed: " + (it.message ?: "Unknown error") }
                    )
                    refresh()
                }
            }
        }
    }

    private val exportVideo = registerForActivityResult(ActivityResultContracts.CreateDocument("video/*")) { uri ->
        val video = videoBeingExported
        videoBeingExported = null
        if (uri == null || video == null) return@registerForActivityResult
        status.text = "Exporting ${video.name}…"
        imports.execute {
            val result = runCatching {
                val source = store.fileFor(video)
                contentResolver.openOutputStream(uri, "wt")?.use { output -> VideoExporter.copy(source, output) }
                    ?: error("The selected location could not be opened.")
            }
            if (result.isFailure) runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) status.text = result.fold(
                    { "Exported ${video.name} (${readableSize(it)}). The offline copy remains saved." },
                    { "Export failed: ${it.message ?: "Could not write the file."}" }
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        list = findViewById(R.id.videoList)
        list.addView(TextView(this).apply {
            text = getString(R.string.loading_library)
            setPadding(0, 20, 0, 20)
        })
        downloadList = findViewById(R.id.downloadList)
        status = findViewById(R.id.status)
        importButton = findViewById(R.id.importVideo)
        saveUrlButton = findViewById(R.id.saveUrl)
        wifiOnlyCheckbox = findViewById(R.id.wifiOnlyDownloads)
        wifiOnlyCheckbox.isChecked = downloadPrefs.getBoolean("wifi_only", true)
        wifiOnlyCheckbox.setOnCheckedChangeListener { _, checked ->
            downloadPrefs.edit().putBoolean("wifi_only", checked).apply()
        }
        urlInput = findViewById(R.id.videoUrl)
        videoSourcesButton = findViewById(R.id.videoSources)
        queueSettingsButton = findViewById(R.id.queueSettings)
        storageSummary = findViewById(R.id.storageSummary)
        queueSettingsButton.setOnClickListener { chooseConcurrency() }
        importButton.setOnClickListener { selectVideo.launch(arrayOf("video/*")) }
        saveUrlButton.setOnClickListener { startDownload() }
        videoSourcesButton.setOnClickListener { showVideoSources() }
        handleIncomingShare(intent)
        // onResume will render once after creation (and again when returning from playback).
        // Avoid double-reading and double-building the library during cold startup.
    }

    private fun chooseConcurrency() {
        val current = queue().concurrency()
        AlertDialog.Builder(this)
            .setTitle("Simultaneous downloads")
            .setSingleChoiceItems(arrayOf("1 download", "2 downloads (default)", "3 downloads"), current - 1, null)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { dialog, _ ->
                val selected = (dialog as AlertDialog).listView.checkedItemPosition + 1
                if (selected in 1..3) imports.execute {
                    runCatching { queue().setConcurrency(selected) }
                    runOnUiThread { queueSettingsButton.text = "Download queue: $selected at a time"; requestDownloadsRefresh() }
                }
            }.show()
    }

    override fun onResume() {
        super.onResume()
        downloadsVisible = true
        if (::list.isInitialized) {
            refresh()
            handler.removeCallbacks(refreshDownloads)
            handler.post(refreshDownloads)
        }
    }

    override fun onPause() {
        downloadsVisible = false
        handler.removeCallbacks(refreshDownloads)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShare(intent)
    }

    private fun handleIncomingShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (shared.isNotEmpty()) {
            val url = (DownloadUrlValidator.validate(shared) as? UrlValidation.Valid)?.url
                ?: SharedVideoLink.extract(shared)
            if (url == null) {
                status.text = "The shared text did not contain a valid HTTP or HTTPS link."
                return
            }
            urlInput.setText(url)
            urlInput.setSelection(url.length)
            status.text = "Link received. Review it, then choose Save for offline."
        }
    }

    private fun startDownload() {
        when (val validation = DownloadUrlValidator.validate(urlInput.text.toString())) {
            is UrlValidation.Invalid -> status.text = validation.message
            is UrlValidation.Valid -> {
                val unsupported = PageLinkSupport.unsupportedMessage(validation.url)
                if (unsupported != null) {
                    status.text = unsupported
                    return
                }
                saveUrlButton.isEnabled = false
                if (pageResolver.isKnownPage(validation.url)) {
                    status.text = "Checking available video qualities…"
                    imports.execute {
                        val result = pageResolver.resolve(validation.url)
                        runOnUiThread {
                            saveUrlButton.isEnabled = true
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            when (result) {
                                is MediaPageResolution.Found -> showVideoVariants(result.media)
                                is MediaPageResolution.Unsupported -> status.text = result.message
                                is MediaPageResolution.Failed -> status.text = "Could not check this page: ${result.message}"
                            }
                        }
                    }
                } else {
                    enqueueDownload(validation.url, DownloadFilePolicy.title(validation.url))
                }
            }
        }
    }

    private fun enqueueDownload(url: String, title: String) {
        val wifiOnly = wifiOnlyCheckbox.isChecked
        saveUrlButton.isEnabled = false
        status.text = "Adding download…"
        imports.execute {
            val result = runCatching { queue().enqueue(url, title, wifiOnly) }
            runOnUiThread {
                saveUrlButton.isEnabled = true
                if (isFinishing || isDestroyed) return@runOnUiThread
                status.text = result.fold(
                    onSuccess = {
                        if (wifiOnly) "Download queued (unmetered networks only)."
                        else "Download queued (metered data allowed)."
                    },
                    onFailure = { "Could not start download: " + (it.message ?: "Unknown error") }
                )
                requestDownloadsRefresh()
            }
        }
    }

    private fun showVideoVariants(media: ResolvedMediaPage) {
        val options = media.variants.map { variant ->
            val size = variant.sizeBytes?.let { " · ${readableSize(it)}" }.orEmpty()
            "${variant.label}$size"
        }.toTypedArray()
        val content = layoutInflater.inflate(R.layout.dialog_video_variants, null)
        content.findViewById<TextView>(R.id.variantDetails).text =
            "${media.source}\n${media.rightsNote}\nChoose a quality to download:"
        val variantList = content.findViewById<ListView>(R.id.videoVariants).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, options)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(media.title)
            .setView(content)
            .setNegativeButton("Cancel", null)
            .create()
        variantList.setOnItemClickListener { _, _, selected, _ ->
            dialog.dismiss()
            val variant = media.variants[selected]
            enqueueDownload(variant.url, "${media.title} (${variant.label})")
        }
        dialog.show()
    }

    private fun readableSize(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> "${bytes / 1_000_000_000L} GB"
        bytes >= 1_000_000L -> "${bytes / 1_000_000L} MB"
        bytes >= 1_000L -> "${bytes / 1_000L} KB"
        else -> "$bytes B"
    }

    private fun showVideoSources() {
        AlertDialog.Builder(this)
            .setTitle("Video sites and support")
            .setMessage(VideoSiteCatalog.sites.joinToString("\n\n") { "${it.name} — ${it.status}" })
            .setPositiveButton("Done", null)
            .show()
    }

    private fun queue(): DownloadQueue = downloadQueue ?: DownloadQueue(applicationContext, store)
        .also { downloadQueue = it }

    /** DownloadManager queries and JSON updates must never block the UI thread. */
    private fun requestDownloadsRefresh() {
        if (!downloadsVisible || isFinishing || isDestroyed) return
        imports.execute {
            val result = runCatching {
                val snapshots = queue().snapshots()
                // Receiver may finalize a download while the screen is open.
                // Compare library IDs without rebuilding the list on every poll.
                Triple(snapshots, store.all().map { it.id }.toSet(), queue().storageUsage())
            }
            runOnUiThread {
                if (!downloadsVisible || isFinishing || isDestroyed ||
                    !::downloadList.isInitialized) return@runOnUiThread
                result.onSuccess { (snapshots, libraryIds, usage) ->
                    if (libraryIds != lastRenderedVideoIds) refresh()
                    renderDownloads(snapshots)
                    queueSettingsButton.text = "Download queue: ${queue().concurrency()} at a time"
                    storageSummary.text = "Saved ${readableSize(usage.savedBytes)} · Incomplete ${readableSize(usage.incompleteBytes)} · Free ${readableSize(usage.availableBytes)}"
                    scheduleDownloadsRefresh(DownloadPollPolicy.interval(snapshots.map { it.state }))
                }.onFailure {
                    status.text = "Could not check downloads: " + (it.message ?: "Unknown error")
                    scheduleDownloadsRefresh(DownloadPollPolicy.IDLE_DELAY_MS)
                }
            }
        }
    }

    private fun renderDownloads(snapshots: List<DownloadSnapshot>) {
        // Avoid rebuilding every button and resetting the scroll view on every poll.
        val key = snapshots.joinToString("|") {
            "${it.record.downloadId}:${it.record.title}:${it.state}:${it.detail}:${it.record.systemDownloadId}"
        }
        val updateRows = lastDownloadRowsKey != key
        if (updateRows) {
            lastDownloadRowsKey = key
            findViewById<TextView>(R.id.downloadListTitle).visibility =
                if (snapshots.isEmpty()) View.GONE else View.VISIBLE
            downloadList.removeAllViews()
        }
        snapshots.forEach { snapshot ->
            if (snapshot.state == DownloadState.COMPLETE) {
                val systemId = snapshot.record.systemDownloadId
                if (systemId != null && finalizing.add(snapshot.record.downloadId)) {
                    imports.execute {
                        val result = runCatching { queue().publishCompleted(systemId) }
                        runOnUiThread {
                            finalizing.remove(snapshot.record.downloadId)
                            result.onSuccess { published ->
                                if (published) status.text = "Saved offline: ${snapshot.record.title}"
                            }.onFailure {
                                status.text = "Could not finish download: " + (it.message ?: "Unknown error")
                            }
                            refresh()
                            requestDownloadsRefresh()
                        }
                    }
                }
            }
            if (!updateRows) return@forEach
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(TextView(this).apply {
                text = "${snapshot.record.title} · ${snapshot.detail}"
                setPadding(0, 4, 8, 4)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (snapshot.state == DownloadState.FAILED) {
                row.addView(Button(this).apply {
                    text = "Retry"
                    setOnClickListener {
                        isEnabled = false
                        imports.execute {
                            val result = runCatching { queue().retry(snapshot.record.downloadId) }
                            runOnUiThread {
                                result.onSuccess { status.text = "Retry queued." }
                                    .onFailure { status.text = "Retry failed: " + it.message }
                                lastDownloadRowsKey = null
                                requestDownloadsRefresh()
                            }
                        }
                    }
                })
                row.addView(Button(this).apply {
                    text = "Remove"
                    setOnClickListener {
                        isEnabled = false
                        imports.execute {
                            val result = runCatching { queue().cancel(snapshot.record.downloadId) }
                            runOnUiThread {
                                result.onFailure { status.text = "Could not remove download: " + it.message }
                                lastDownloadRowsKey = null
                                requestDownloadsRefresh()
                            }
                        }
                    }
                })
            } else {
                if (snapshot.state == DownloadState.QUEUED && snapshot.record.systemDownloadId == null) {
                    row.addView(Button(this).apply {
                        text = "↑"; contentDescription = "Move up"
                        setOnClickListener { imports.execute { queue().move(snapshot.record.downloadId, -1); runOnUiThread { lastDownloadRowsKey = null; requestDownloadsRefresh() } } }
                    })
                    row.addView(Button(this).apply {
                        text = "↓"; contentDescription = "Move down"
                        setOnClickListener { imports.execute { queue().move(snapshot.record.downloadId, 1); runOnUiThread { lastDownloadRowsKey = null; requestDownloadsRefresh() } } }
                    })
                }
                row.addView(Button(this).apply {
                    text = "Cancel"
                    setOnClickListener {
                        isEnabled = false
                        imports.execute {
                            val result = runCatching { queue().cancel(snapshot.record.downloadId) }
                            runOnUiThread {
                                result.onFailure { status.text = "Could not cancel download: " + it.message }
                                lastDownloadRowsKey = null
                                requestDownloadsRefresh()
                            }
                        }
                    }
                })
            }
            downloadList.addView(row)
        }
    }

    private fun renameVideo(video: StoredVideo) {
        val input = EditText(this).apply {
            setSingleLine(true)
            setText(video.name)
            setSelection(text.length)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Rename video")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text.toString()
                status.text = "Renaming video…"
                imports.execute {
                    val result = runCatching { store.rename(video.id, newName) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        result.onSuccess { renamed ->
                            status.text = if (renamed) "Video renamed." else "This video no longer exists."
                            refresh()
                        }.onFailure {
                            status.text = "Rename failed: " + (it.message ?: "Unknown error")
                        }
                    }
                }
            }.show()
    }

    private fun confirmDelete(video: StoredVideo) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Delete offline video?")
            .setMessage(video.name)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                status.text = "Deleting video…"
                imports.execute {
                    val result = runCatching { store.remove(video.id) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        result.onSuccess {
                            status.text = "Video deleted."
                            refresh()
                        }.onFailure {
                            status.text = "Delete failed: " + (it.message ?: "Unknown error")
                        }
                    }
                }
            }.show()
    }

    /** Read and decode library.json on the worker; only render already-loaded data on UI. */
    private fun refresh() {
        if (isFinishing || isDestroyed || !::list.isInitialized) return
        val generation = ++libraryRequestGeneration
        imports.execute {
            val result = runCatching { store.all() }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != libraryRequestGeneration) {
                    return@runOnUiThread
                }
                result.onSuccess { renderLibrary(it) }
                    .onFailure { status.text = "Could not read the library: " + it.message }
            }
        }
    }

    private fun renderLibrary(videos: List<StoredVideo>) {
        list.removeAllViews()
        lastRenderedVideoIds = videos.map { it.id }.toSet()
        if (videos.isEmpty()) {
            list.addView(TextView(this).apply {
                text = getString(R.string.empty_library)
                textSize = 16f
                setPadding(0, 20, 0, 20)
            })
            return
        }
        videos.asReversed().forEach { video ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 14, 0, 14)
            }
            row.addView(TextView(this).apply {
                text = video.name
                textSize = 17f
                maxLines = 2
            })
            val resume = PlaybackCheckpoint.resumeAt(video.positionMs, video.durationMs)
            val detail = when {
                video.positionMs > 0L && video.durationMs > 0L && resume == 0L -> "Watched"
                resume > 0L -> "Resume at " + DateUtils.formatElapsedTime(resume / 1000)
                else -> "Not started"
            }
            row.addView(TextView(this).apply {
                text = detail + " · " + (video.sizeBytes / 1024 / 1024) + " MB"
                setPadding(0, 4, 0, 4)
            })
            val buttons = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            buttons.addView(Button(this).apply {
                text = "Play"
                setOnClickListener {
                    startActivity(Intent(this@MainActivity, PlaybackActivity::class.java)
                        .putExtra(PlaybackActivity.EXTRA_VIDEO_ID, video.id))
                }
            })
            buttons.addView(Button(this).apply {
                text = "More"
                setOnClickListener {
                    PopupMenu(this@MainActivity, this).apply {
                        menu.add("Rename").setOnMenuItemClickListener {
                            renameVideo(video)
                            true
                        }
                        menu.add("Delete").setOnMenuItemClickListener {
                            confirmDelete(video)
                            true
                        }
                        menu.add("Export video…").setOnMenuItemClickListener {
                            val extension = video.fileName.substringAfterLast('.', "mp4")
                            videoBeingExported = video
                            exportVideo.launch(video.name.substringBeforeLast('.', video.name) + "." + extension)
                            true
                        }
                        show()
                    }
                }
            })
            row.addView(buttons)
            row.addView(View(this).apply {
                setBackgroundColor(0x66AAAAAA)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 1
                )
            })
            list.addView(row)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshDownloads)
        imports.shutdown()
        super.onDestroy()
    }
}

