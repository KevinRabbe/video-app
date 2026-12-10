package dev.kevinrabbe.videoapp

import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val store by lazy { LibraryStore(applicationContext) }
    private val imports = Executors.newSingleThreadExecutor()
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var importButton: Button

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        list = findViewById(R.id.videoList)
        status = findViewById(R.id.status)
        importButton = findViewById(R.id.importVideo)
        importButton.setOnClickListener { selectVideo.launch(arrayOf("video/*")) }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (::list.isInitialized) refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        val videos = runCatching { store.all() }
            .getOrElse { status.text = "Could not read the library: " + it.message; return }
        if (videos.isEmpty()) {
            list.addView(TextView(this).apply {
                text = getString(R.string.empty_library)
                textSize = 16f
                setPadding(0, 20, 0, 20)
            })
            return
        }
        videos.forEach { video ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 14, 0, 14)
            }
            row.addView(TextView(this).apply {
                text = video.name
                textSize = 17f
                maxLines = 2
            })
            val detail = if (video.positionMs > 0L) {
                "Resume at " + DateUtils.formatElapsedTime(video.positionMs / 1000)
            } else {
                "Not started"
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
                text = "Delete"
                setOnClickListener {
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("Delete offline video?")
                        .setMessage(video.name)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete") { _, _ ->
                            runCatching { store.remove(video.id) }
                                .onFailure { status.text = "Delete failed: " + it.message }
                            refresh()
                        }.show()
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
        imports.shutdown()
        super.onDestroy()
    }
}

