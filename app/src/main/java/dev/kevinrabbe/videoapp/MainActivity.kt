package dev.kevinrabbe.videoapp

import android.content.Intent
import android.graphics.Color
import android.provider.DocumentsContract
import android.app.AlertDialog
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.text.InputType
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Spinner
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
    private lateinit var queueProgressSummary: TextView
    private lateinit var createSeriesButton: Button
    private lateinit var addBatchButton: Button
    private lateinit var cleanupSettingsButton: Button
    private lateinit var searchLibrary: EditText
    private lateinit var libraryFilterButton: Button
    private lateinit var librarySortButton: Button
    private var videoBeingExported: StoredVideo? = null
    private var libraryVideos: List<StoredVideo> = emptyList()
    private var librarySeries: List<SeriesGroup> = emptyList()
    private var libraryQuery = ""
    private var libraryFilter = LibraryFilter.ALL
    private var librarySort = LibrarySort.NEWEST
    private var libraryRenderGeneration = 0L
    private val thumbnails by lazy { VideoThumbnailCache(applicationContext) }
    private val downloadPrefs by lazy { getSharedPreferences("download_settings", MODE_PRIVATE) }
    private var pageResolver: MediaPageLinkResolver = MediaPageResolver()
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
                VideoExporter.export(
                    source,
                    { contentResolver.openOutputStream(uri, "wt") }
                ) {
                    DocumentsContract.deleteDocument(contentResolver, uri)
                } ?: error("The selected location could not be opened.")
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
        queueProgressSummary = findViewById(R.id.queueProgressSummary)
        createSeriesButton = findViewById(R.id.createSeries)
        addBatchButton = findViewById(R.id.addBatch)
        cleanupSettingsButton = findViewById(R.id.cleanupSettings)
        updateCleanupLabel()
        addBatchButton.setOnClickListener { showBatchDialog() }
        cleanupSettingsButton.setOnClickListener { chooseCleanupRetention() }
        searchLibrary = findViewById(R.id.searchLibrary)
        libraryFilterButton = findViewById(R.id.libraryFilter)
        librarySortButton = findViewById(R.id.librarySort)
        createSeriesButton.setOnClickListener { promptSeriesName(null) }
        searchLibrary.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                libraryQuery = s?.toString().orEmpty()
                renderLibrary(libraryVideos, librarySeries)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        libraryFilterButton.setOnClickListener { chooseLibraryFilter() }
        librarySortButton.setOnClickListener { chooseLibrarySort() }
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
            runAutomaticCleanup()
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

    private fun showBatchDialog() {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val links = EditText(this).apply {
            id = R.id.batchLinks
            hint = "One direct MP4/WebM URL or supported page per line. Optional format: URL | title"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP
        }
        val seriesSpinner = Spinner(this)
        val seriesOptions = listOf("No series") + librarySeries.map { it.name }
        seriesSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, seriesOptions)
        val season = EditText(this).apply {
            hint = "Optional season"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
        }
        val firstEpisode = EditText(this).apply {
            hint = "Optional first episode number"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
        }
        fields.addView(links)
        fields.addView(TextView(this).apply { text = "Assign queued videos to (optional):" })
        fields.addView(seriesSpinner)
        fields.addView(season)
        fields.addView(firstEpisode)
        val dialog = AlertDialog.Builder(this).setTitle(R.string.add_batch)
            .setView(fields).setNegativeButton("Cancel", null)
            .setPositiveButton("Review downloads", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val seriesId = librarySeries.getOrNull(seriesSpinner.selectedItemPosition - 1)?.id
                    .takeIf { seriesSpinner.selectedItemPosition > 0 }
                val rawLines = links.text.toString()
                val seasonNumber = season.text.toString().toIntOrNull()
                val episodeNumber = firstEpisode.text.toString().toIntOrNull()
                dialog.dismiss()
                resolveBatch(rawLines, seriesId, seasonNumber, episodeNumber)
            }
        }
        dialog.show()
    }

    private fun resolveBatch(
        rawLines: String,
        seriesId: String?,
        seasonNumber: Int?,
        firstEpisodeNumber: Int?
    ) {
        val wifiOnly = wifiOnlyCheckbox.isChecked
        addBatchButton.isEnabled = false
        status.text = "Checking batch links…"
        imports.execute {
            val errors = mutableListOf<String>()
            val candidates = mutableListOf<BatchDownloadItem>()
            when (val parsed = BatchInputParser.parse(rawLines)) {
                is BatchInputResult.Invalid -> errors += parsed.message
                is BatchInputResult.Valid -> {
                    for (line in parsed.lines) {
                        if (line.url.isBlank()) {
                            errors += "Line ${line.lineNumber}: enter a valid HTTP or HTTPS URL."
                            continue
                        }
                        val unsupported = PageLinkSupport.unsupportedMessage(line.url)
                        if (unsupported != null) {
                            errors += "Line ${line.lineNumber}: $unsupported"
                            continue
                        }
                        if (pageResolver.isKnownPage(line.url)) {
                            when (val resolution = runCatching { pageResolver.resolve(line.url) }
                                .getOrElse { MediaPageResolution.Failed(it.message ?: "Could not check this page.") }) {
                                is MediaPageResolution.Found -> {
                                    val media = resolution.media
                                    if (media.variants.isEmpty()) {
                                        errors += "Line ${line.lineNumber}: this page has no supported downloadable files."
                                    } else {
                                        candidates += BatchDownloadItem(
                                            lineNumber = line.lineNumber,
                                            sourceUrl = line.url,
                                            title = (line.titleOverride ?: media.title).take(200),
                                            source = media.source,
                                            rightsNote = media.rightsNote,
                                            variants = media.variants
                                        )
                                    }
                                }
                                is MediaPageResolution.Unsupported -> errors += "Line ${line.lineNumber}: ${resolution.message}"
                                is MediaPageResolution.Failed -> errors += "Line ${line.lineNumber}: ${resolution.message}"
                            }
                        } else {
                            val extension = DownloadFilePolicy.extension(null, line.url)
                            if (extension == null) {
                                errors += "Line ${line.lineNumber}: use a direct MP4/WebM file link or a supported video page."
                            } else {
                                candidates += BatchDownloadItem(
                                    lineNumber = line.lineNumber,
                                    sourceUrl = line.url,
                                    title = (line.titleOverride ?: DownloadFilePolicy.title(line.url)).take(200),
                                    source = "Direct ${extension.uppercase()} link",
                                    rightsNote = "Confirm that you have permission to save this file.",
                                    variants = listOf(MediaVariant(line.url, "Direct ${extension.uppercase()}", 0, null))
                                )
                            }
                        }
                    }
                }
            }
            runOnUiThread {
                addBatchButton.isEnabled = true
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (candidates.isEmpty()) {
                    status.text = if (errors.isEmpty()) "Add at least one link." else errors.take(5).joinToString("\n")
                } else {
                    showBatchReview(candidates, errors, seriesId, seasonNumber, firstEpisodeNumber, wifiOnly)
                }
            }
        }
    }

    private fun showBatchReview(
        items: List<BatchDownloadItem>,
        errors: List<String>,
        seriesId: String?,
        seasonNumber: Int?,
        firstEpisodeNumber: Int?,
        wifiOnly: Boolean
    ) {
        val selectedVariants = MutableList(items.size) { 0 }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        content.addView(TextView(this).apply {
            text = buildString {
                append("${items.size} item${if (items.size == 1) "" else "s"} ready. Tap an item to cycle its available quality.")
                if (errors.isNotEmpty()) append("\n\n${errors.size} line${if (errors.size == 1) " was" else "s were"} skipped:\n${errors.take(5).joinToString("\n")}")
            }
            setPadding(0, 0, 0, dp(8))
        })
        val rows = ListView(this)
        val adapter = object : ArrayAdapter<BatchDownloadItem>(
            this, android.R.layout.simple_list_item_2, android.R.id.text1, items
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent)
                val item = items[position]
                val variant = item.variants[selectedVariants[position]]
                row.findViewById<TextView>(android.R.id.text1).text = item.title
                val size = variant.sizeBytes?.let { " · ${readableSize(it)}" }.orEmpty()
                row.findViewById<TextView>(android.R.id.text2).text =
                    "${item.source} · ${variant.label}$size\n${item.rightsNote}"
                return row
            }
        }
        rows.adapter = adapter
        rows.setOnItemClickListener { _, _, position, _ ->
            selectedVariants[position] = (selectedVariants[position] + 1) % items[position].variants.size
            adapter.notifyDataSetChanged()
        }
        content.addView(rows, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(300)
        ))
        val dialog = AlertDialog.Builder(this).setTitle("Review batch")
            .setView(content).setNegativeButton("Cancel", null)
            .setPositiveButton("Add to queue", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val chosen = items.mapIndexed { index, item -> item to item.variants[selectedVariants[index]] }
                dialog.dismiss()
                enqueueResolvedBatch(chosen, seriesId, seasonNumber, firstEpisodeNumber, wifiOnly)
            }
        }
        dialog.show()
        status.text = "Review the resolved links and confirm before adding downloads."
    }

    private fun enqueueResolvedBatch(
        items: List<Pair<BatchDownloadItem, MediaVariant>>,
        seriesId: String?,
        seasonNumber: Int?,
        firstEpisodeNumber: Int?,
        wifiOnly: Boolean
    ) {
        addBatchButton.isEnabled = false
        status.text = "Adding confirmed downloads to the queue…"
        imports.execute {
            var queued = 0
            var duplicates = 0
            var nextEpisode = firstEpisodeNumber
            val seen = mutableSetOf<String>()
            val errors = mutableListOf<String>()
            for ((item, variant) in items) {
                if (!seen.add(variant.url)) {
                    duplicates++
                    continue
                }
                val suggestion = EpisodeMetadataSuggester.suggest(item.title)
                val episode = suggestion?.episodeNumber ?: nextEpisode
                val season = suggestion?.seasonNumber ?: seasonNumber
                val title = if (item.variants.size > 1) "${item.title} (${variant.label})" else item.title
                val result = runCatching {
                    queue().enqueue(variant.url, title, wifiOnly, seriesId, season, episode)
                }
                if (result.isSuccess) {
                    queued++
                    if (nextEpisode != null) nextEpisode++
                } else if (result.exceptionOrNull()?.message?.contains("already in the download list") == true) {
                    duplicates++
                } else {
                    errors += "Line ${item.lineNumber}: ${result.exceptionOrNull()?.message ?: "could not queue"}"
                }
            }
            runOnUiThread {
                addBatchButton.isEnabled = true
                if (isFinishing || isDestroyed) return@runOnUiThread
                val summary = mutableListOf("$queued queued", "$duplicates duplicates skipped")
                if (errors.isNotEmpty()) summary += "${errors.size} could not be added"
                status.text = summary.joinToString(" · ") +
                    if (errors.isEmpty()) "" else "\n" + errors.take(5).joinToString("\n")
                lastDownloadRowsKey = null
                requestDownloadsRefresh()
            }
        }
    }

    private fun chooseCleanupRetention() {
        val days = intArrayOf(0, 7, 30, 90)
        val labels = arrayOf("Off (default)", "After 7 days", "After 30 days", "After 90 days")
        val selected = days.indexOf(downloadPrefs.getInt("cleanup_retention_days", 0)).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("Automatic watched-video cleanup")
            .setMessage("Watched videos are eligible only after the selected time. Protected videos are always kept.")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                downloadPrefs.edit().putInt("cleanup_retention_days", days[which]).apply()
                updateCleanupLabel()
                dialog.dismiss()
                runAutomaticCleanup()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun updateCleanupLabel() {
        if (!::cleanupSettingsButton.isInitialized) return
        val days = downloadPrefs.getInt("cleanup_retention_days", 0)
        cleanupSettingsButton.text = if (days == 0) getString(R.string.cleanup_off)
            else "Watched video cleanup: after $days days"
    }

    private fun runAutomaticCleanup() {
        val days = downloadPrefs.getInt("cleanup_retention_days", 0)
        if (days !in 1..365) return
        imports.execute {
            val result = runCatching { store.removeWatchedOlderThan(days) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess { count ->
                    if (count > 0) {
                        status.text = "Removed $count expired watched video${if (count == 1) "" else "s"}."
                        refresh()
                    }
                }.onFailure { status.text = "Automatic cleanup failed: ${it.message}" }
            }
        }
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
                    renderQueueProgress(snapshots)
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

    private fun renderQueueProgress(snapshots: List<DownloadSnapshot>) {
        val progress = QueueProgressPolicy.summarize(snapshots)
        if (progress == null) {
            queueProgressSummary.visibility = View.GONE
            queueProgressSummary.text = ""
            return
        }
        val knownBytes = if (progress.bytesTotal > 0L) {
            val percent = (progress.bytesDownloaded.toDouble() / progress.bytesTotal * 100.0)
                .toInt().coerceIn(0, 100)
            " · ${readableSize(progress.bytesDownloaded)} of ${readableSize(progress.bytesTotal)} ($percent%)"
        } else ""
        queueProgressSummary.text = "Queue: ${progress.videoCount} videos · ${progress.queuedCount} waiting · " +
            "${progress.runningCount} downloading · ${progress.pausedCount} paused · ${progress.failedCount} failed" +
            knownBytes
        queueProgressSummary.visibility = View.VISIBLE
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
            val result = runCatching { store.all() to store.allSeries() }
            runOnUiThread {
                if (isFinishing || isDestroyed || generation != libraryRequestGeneration) {
                    return@runOnUiThread
                }
                result.onSuccess { (videos, groups) -> renderLibrary(videos, groups) }
                    .onFailure { status.text = "Could not read the library: " + it.message }
            }
        }
    }

    private fun renderLibrary(videos: List<StoredVideo>, groups: List<SeriesGroup> = librarySeries) {
        libraryVideos = videos
        librarySeries = groups
        val renderGeneration = ++libraryRenderGeneration
        list.removeAllViews()
        lastRenderedVideoIds = videos.map { it.id }.toSet()
        val visible = LibraryViewPolicy.filterAndSort(videos, groups, libraryQuery, libraryFilter, librarySort)
        if (visible.isEmpty()) {
            list.addView(TextView(this).apply {
                text = if (videos.isEmpty()) getString(R.string.empty_library) else "No videos match these filters."
                textSize = 16f
                setPadding(0, 20, 0, 20)
            })
            return
        }
        val continued = if (libraryFilter == LibraryFilter.ALL) {
            visible.filter { LibraryViewPolicy.state(it) == VideoWatchState.IN_PROGRESS }
        } else emptyList()
        if (continued.isNotEmpty()) {
            addLibraryHeading("Continue Watching")
            continued.forEach { addVideoRow(it, renderGeneration) }
        }
        val remaining = visible.filterNot { video -> continued.any { it.id == video.id } }
        val bySeries = remaining.filter { item -> groups.any { it.id == item.seriesId } }
            .groupBy { it.seriesId }
        groups.sortedBy { it.name.lowercase() }.forEach { group ->
            val episodes = bySeries[group.id].orEmpty()
            if (episodes.isNotEmpty()) {
                addSeriesHeading(group)
                episodes.forEach { addVideoRow(it, renderGeneration) }
            }
        }
        val ungrouped = remaining.filter { item -> groups.none { it.id == item.seriesId } }
        if (ungrouped.isNotEmpty()) {
            addLibraryHeading("Videos")
            ungrouped.forEach { addVideoRow(it, renderGeneration) }
        }
    }

    private fun addLibraryHeading(title: String) {
        list.addView(TextView(this).apply {
            text = title
            textSize = 19f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 18, 0, 8)
        })
    }

    private fun addSeriesHeading(group: SeriesGroup) {
        val heading = Button(this).apply {
            text = group.name + "  ⋮"
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setOnClickListener { showSeriesActions(group) }
        }
        list.addView(heading)
    }

    private fun addVideoRow(video: StoredVideo, renderGeneration: Long) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 14, 0, 14)
            }
            val content = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val thumbnail = ImageView(this).apply {
                tag = video.id
                setBackgroundColor(Color.rgb(38, 42, 48))
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "Thumbnail for ${video.name}"
                layoutParams = LinearLayout.LayoutParams(dp(112), dp(64)).apply { marginEnd = dp(12) }
            }
            content.addView(thumbnail)
            val textColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            textColumn.addView(TextView(this).apply {
                text = video.name
                textSize = 17f
                maxLines = 2
            })
            val resume = PlaybackCheckpoint.resumeAt(video.positionMs, video.durationMs)
            val detail = when (LibraryViewPolicy.state(video)) {
                VideoWatchState.WATCHED -> "Watched"
                VideoWatchState.IN_PROGRESS -> if (resume > 0L) "In progress · resume at " + DateUtils.formatElapsedTime(resume / 1000) else "In progress"
                VideoWatchState.UNWATCHED -> "Unwatched"
            }
            val episode = if (video.seasonNumber != null || video.episodeNumber != null) {
                " · " + listOfNotNull(video.seasonNumber?.let { "S%02d".format(it) }, video.episodeNumber?.let { "E%02d".format(it) }).joinToString("")
            } else ""
            textColumn.addView(TextView(this).apply {
                text = detail + episode + " · " + readableSize(video.sizeBytes)
                setPadding(0, 4, 0, 4)
            })
            content.addView(textColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(content)
            imports.execute {
                val bitmap = runCatching { thumbnails.thumbnailFor(video, store) }.getOrNull()
                if (bitmap != null) runOnUiThread {
                    if (!isFinishing && !isDestroyed && renderGeneration == libraryRenderGeneration && thumbnail.tag == video.id) {
                        thumbnail.setImageBitmap(bitmap)
                    } else bitmap.recycle()
                }
            }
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
                        menu.add("Assign to series…").setOnMenuItemClickListener {
                            chooseSeriesForVideo(video)
                            true
                        }
                        menu.add(if (video.protectedFromCleanup) "Allow automatic cleanup" else "Protect from automatic cleanup")
                            .setOnMenuItemClickListener {
                                imports.execute {
                                    val protected = !video.protectedFromCleanup
                                    store.setCleanupProtection(video.id, protected)
                                    runOnUiThread {
                                        status.text = if (protected) "Video protected from automatic cleanup." else "Video can be removed by automatic cleanup."
                                        refresh()
                                    }
                                }
                                true
                            }
                        menu.add("Edit season/episode…").setOnMenuItemClickListener {
                            editEpisodeMetadata(video)
                            true
                        }
                        menu.add(if (LibraryViewPolicy.state(video) == VideoWatchState.WATCHED) "Mark unwatched" else "Mark watched")
                            .setOnMenuItemClickListener {
                                imports.execute { store.setWatched(video.id, LibraryViewPolicy.state(video) != VideoWatchState.WATCHED); runOnUiThread { refresh() } }
                                true
                            }
                        if (video.seriesId != null) menu.add("Remove from series").setOnMenuItemClickListener {
                            imports.execute { store.assignSeries(video.id, null); runOnUiThread { refresh() } }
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun chooseLibraryFilter() {
        val options = arrayOf("All videos", "Unwatched", "In progress", "Watched")
        AlertDialog.Builder(this).setTitle("Filter library")
            .setSingleChoiceItems(options, libraryFilter.ordinal) { dialog, which ->
                libraryFilter = LibraryFilter.values()[which]
                libraryFilterButton.text = "Filter: " + options[which]
                dialog.dismiss()
                renderLibrary(libraryVideos, librarySeries)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun chooseLibrarySort() {
        val options = arrayOf("Newest first", "Title", "File size", "Series episode order")
        AlertDialog.Builder(this).setTitle("Sort library")
            .setSingleChoiceItems(options, librarySort.ordinal) { dialog, which ->
                librarySort = LibrarySort.values()[which]
                librarySortButton.text = "Sort: " + options[which]
                dialog.dismiss()
                renderLibrary(libraryVideos, librarySeries)
            }.setNegativeButton("Cancel", null).show()
    }

    private fun promptSeriesName(initial: String?, onCreated: ((SeriesGroup) -> Unit)? = null) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            setText(initial.orEmpty())
            hint = "Series name"
        }
        AlertDialog.Builder(this).setTitle(if (initial == null) "Create series" else "Create series for video")
            .setView(input).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val enteredName = input.text.toString()
                imports.execute {
                    val result = runCatching { store.createSeries(enteredName) }
                    runOnUiThread {
                        result.onSuccess { group ->
                            if (onCreated != null) onCreated(group)
                            else status.text = "Series created: ${group.name}"
                        }.onFailure { status.text = "Could not create series: ${it.message}" }
                        refresh()
                    }
                }
            }.show()
    }

    private fun chooseSeriesForVideo(video: StoredVideo) {
        val groups = librarySeries
        val options = listOf("No series") + groups.map { it.name } + "Create new series…"
        AlertDialog.Builder(this).setTitle("Organize ${video.name}")
            .setItems(options.toTypedArray()) { _, which ->
                when {
                    which == 0 -> updateVideoSeries(video.id, null)
                    which == options.lastIndex -> {
                        val suggestion = EpisodeMetadataSuggester.suggest(video.name)?.seriesName
                        val input = EditText(this).apply { setSingleLine(true); setText(suggestion.orEmpty()); hint = "Series name" }
                        AlertDialog.Builder(this).setTitle("Create series")
                            .setView(input).setNegativeButton("Cancel", null)
                            .setPositiveButton("Create and assign") { _, _ ->
                                imports.execute {
                                    val name = input.text.toString()
                                    val result = runCatching {
                                        val existing = store.allSeries().firstOrNull { it.name.equals(name.trim(), true) }
                                        existing ?: store.createSeries(name)
                                    }
                                    result.onSuccess { group -> store.assignSeries(video.id, group.id) }
                                    runOnUiThread {
                                        result.onSuccess { status.text = "Added to ${it.name}." }
                                            .onFailure { status.text = "Could not assign series: ${it.message}" }
                                        refresh()
                                    }
                                }
                            }.show()
                    }
                    else -> updateVideoSeries(video.id, groups[which - 1].id)
                }
            }.show()
    }

    private fun updateVideoSeries(videoId: String, seriesId: String?) {
        imports.execute {
            val result = runCatching { store.assignSeries(videoId, seriesId) }
            runOnUiThread {
                result.onSuccess { status.text = "Series assignment saved." }
                    .onFailure { status.text = "Could not update series: ${it.message}" }
                refresh()
            }
        }
    }

    private fun editEpisodeMetadata(video: StoredVideo) {
        val suggestion = EpisodeMetadataSuggester.suggest(video.name)
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val season = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            hint = "Season"
            setText((video.seasonNumber ?: suggestion?.seasonNumber)?.toString().orEmpty())
        }
        val episode = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            hint = "Episode"
            setText((video.episodeNumber ?: suggestion?.episodeNumber)?.toString().orEmpty())
        }
        fields.addView(season, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fields.addView(episode, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        AlertDialog.Builder(this).setTitle("Episode details")
            .setMessage(suggestion?.let { "Filename suggestion: ${it.seriesName}" } ?: "Enter optional season and episode numbers.")
            .setView(fields).setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                imports.execute {
                    val result = runCatching {
                        store.saveEpisodeMetadata(video.id, season.text.toString().toIntOrNull(), episode.text.toString().toIntOrNull())
                    }
                    runOnUiThread {
                        result.onSuccess { status.text = "Episode details saved." }
                            .onFailure { status.text = "Could not save episode details: ${it.message}" }
                        refresh()
                    }
                }
            }.show()
    }

    private fun showSeriesActions(group: SeriesGroup) {
        PopupMenu(this, list).apply {
            menu.add("Rename series").setOnMenuItemClickListener {
                val input = EditText(this@MainActivity).apply { setSingleLine(true); setText(group.name) }
                AlertDialog.Builder(this@MainActivity).setTitle("Rename series")
                    .setView(input).setNegativeButton("Cancel", null)
                    .setPositiveButton("Save") { _, _ -> imports.execute {
                        val result = runCatching { store.renameSeries(group.id, input.text.toString()) }
                        runOnUiThread {
                            result.onSuccess { status.text = "Series renamed." }
                                .onFailure { status.text = "Could not rename series: ${it.message}" }
                            refresh()
                        }
                    } }.show()
                true
            }
            menu.add("Remove series group…").setOnMenuItemClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage("Remove ${group.name} from the library? Its videos will stay saved and become ungrouped.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove series") { _, _ -> imports.execute {
                        val result = runCatching { store.removeSeries(group.id) }
                        runOnUiThread {
                            result.onSuccess { status.text = "Series removed. Its videos are still saved." }
                                .onFailure { status.text = "Could not remove series: ${it.message}" }
                            refresh()
                        }
                    } }.show()
                true
            }
            show()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshDownloads)
        imports.shutdown()
        super.onDestroy()
    }
}


