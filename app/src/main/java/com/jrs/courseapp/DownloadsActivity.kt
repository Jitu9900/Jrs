package com.jrs.courseapp

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DownloadsActivity : AppCompatActivity() {
    private lateinit var body: LinearLayout
    private val workManager by lazy { WorkManager.getInstance(this) }
    private val dateFmt = SimpleDateFormat("MMM d", Locale.US)
    private var lastWorkInfos: List<WorkInfo> = emptyList()
    private val observer = Observer<List<WorkInfo>> {
        lastWorkInfos = (it ?: emptyList()).sortedByDescending { info ->
            when (info.state) {
                WorkInfo.State.RUNNING -> 4
                WorkInfo.State.ENQUEUED -> 3
                WorkInfo.State.FAILED -> 2
                WorkInfo.State.CANCELLED -> 1
                else -> 0
            }
        }
        render(lastWorkInfos)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.applyTheme(this)
        requestNotificationPermissionIfNeeded()

        val root = Ui.page(this)
        root.addView(Ui.header(this, "Offline Downloads", "Parallel fast downloads  •  Saved files", ::finish))

        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Ui.dp(this@DownloadsActivity, 16f),
                Ui.dp(this@DownloadsActivity, 16f),
                Ui.dp(this@DownloadsActivity, 16f),
                Ui.dp(this@DownloadsActivity, 28f)
            )
        }
        root.addView(Ui.scroll(this, body), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        // Observe ALL downloads tagged "jrs_download" so multiple parallel jobs never collide or restart!
        workManager.getWorkInfosByTagLiveData("jrs_download").observe(this, observer)
        if (savedInstanceState == null && intent.hasExtra("downloadUrl")) {
            enqueueFromIntent()
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    private fun enqueueDownload(url: String, token: String, title: String, fileName: String, isPdf: Boolean) {
        val uniqueName = "jrs_dl_${AppConfig.stableHash(url.substringBefore('?'))}"
        val data = workDataOf(
            "url" to url,
            "token" to token,
            "title" to title,
            "fileName" to fileName,
            "isPdf" to isPdf
        )
        val networkType = if (CourseCache.isWifiOnly(this)) NetworkType.UNMETERED else NetworkType.CONNECTED
        val constraints = Constraints.Builder().setRequiredNetworkType(networkType).build()
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(constraints)
            .setInputData(data)
            .addTag("jrs_download")
            .addTag("jrs_title:$title")
            .addTag("jrs_url:$url")
            .addTag("jrs_token:$token")
            .addTag("jrs_file:$fileName")
            .addTag("jrs_pdf:$isPdf")
            .build()

        // ExistingWorkPolicy.KEEP prevents restarting an already-running download when reopening!
        workManager.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.KEEP, request)
    }

    private fun retryDownload(url: String, token: String, title: String, fileName: String, isPdf: Boolean) {
        val uniqueName = "jrs_dl_${AppConfig.stableHash(url.substringBefore('?'))}"
        val data = workDataOf(
            "url" to url,
            "token" to token,
            "title" to title,
            "fileName" to fileName,
            "isPdf" to isPdf
        )
        val networkType = if (CourseCache.isWifiOnly(this)) NetworkType.UNMETERED else NetworkType.CONNECTED
        val constraints = Constraints.Builder().setRequiredNetworkType(networkType).build()
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(constraints)
            .setInputData(data)
            .addTag("jrs_download")
            .addTag("jrs_title:$title")
            .addTag("jrs_url:$url")
            .addTag("jrs_token:$token")
            .addTag("jrs_file:$fileName")
            .addTag("jrs_pdf:$isPdf")
            .build()

        // REPLACE on explicit Retry keeps all .work_* chunk/segment files on disk and skips finished parts!
        workManager.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, request)
    }

    private fun enqueueFromIntent() {
        val title = intent.getStringExtra("downloadTitle") ?: "Download"
        val url = intent.getStringExtra("downloadUrl").orEmpty()
        val token = intent.getStringExtra("downloadToken").orEmpty()
        val fileName = intent.getStringExtra("downloadFileName") ?: "download.bin"
        val isPdf = intent.getBooleanExtra("downloadIsPdf", false)
        enqueueDownload(url, token, title, fileName, isPdf)
        intent.removeExtra("downloadUrl")
    }

    private fun savedFiles(): List<File> =
        CourseCache.downloadsDir(this).listFiles()
            ?.filter {
                it.isFile &&
                    !it.name.endsWith(".part") &&
                    !it.name.endsWith(".new") &&
                    !it.name.endsWith(".backup") &&
                    !it.name.contains(".saved")
            }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    private fun render(infos: List<WorkInfo>) {
        body.removeAllViews()
        val files = savedFiles()
        val totalBytes = files.sumOf { it.length() }
        val activeCount = infos.count { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }

        // Modern Storage Summary Card
        val summaryCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.gradientRounded(
                this@DownloadsActivity,
                if (Ui.isDark) 0xFF064E3B.toInt() else 0xFF0F766E.toInt(),
                if (Ui.isDark) 0xFF1E3A8A.toInt() else 0xFF1D4ED8.toInt(),
                16f
            )
            setPadding(
                Ui.dp(this@DownloadsActivity, 18f),
                Ui.dp(this@DownloadsActivity, 16f),
                Ui.dp(this@DownloadsActivity, 18f),
                Ui.dp(this@DownloadsActivity, 14f)
            )
        }
        summaryCard.addView(Ui.label(this, "${AppConfig.formatBytes(totalBytes)} used offline", 18f, 0xFFFFFFFF.toInt(), bold = true))
        summaryCard.addView(
            Ui.label(this, "${files.size} saved files  •  $activeCount active  •  Parallel mode", 12f, 0xFFD1FAE5.toInt()).apply {
                setPadding(0, Ui.dp(this@DownloadsActivity, 3f), 0, Ui.dp(this@DownloadsActivity, 10f))
            }
        )
        val wifiRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        wifiRow.addView(
            Ui.label(this, "Wi-Fi only downloads", 13f, 0xFFFFFFFF.toInt(), bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        wifiRow.addView(Switch(this).apply {
            isChecked = CourseCache.isWifiOnly(this@DownloadsActivity)
            setOnCheckedChangeListener { _, checked ->
                CourseCache.setWifiOnly(this@DownloadsActivity, checked)
                Toast.makeText(
                    this@DownloadsActivity,
                    if (checked) "New downloads will wait for Wi-Fi" else "Downloads allowed on any network",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })
        summaryCard.addView(wifiRow)
        body.addView(summaryCard)
        body.addView(Ui.space(this, 18))

        // Download Queue Section
        val queueHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        queueHeader.addView(
            Ui.label(this, "Download queue", 16f, Ui.ink, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val finishedCount = infos.count {
            it.state == WorkInfo.State.SUCCEEDED || it.state == WorkInfo.State.CANCELLED || it.state == WorkInfo.State.FAILED
        }
        if (finishedCount > 0) {
            queueHeader.addView(TextView(this).apply {
                text = "Clear finished"
                textSize = 12.5f
                setTextColor(Ui.blue)
                setOnClickListener { workManager.pruneWork() }
            })
        }
        body.addView(queueHeader)
        body.addView(Ui.space(this, 10))

        if (infos.isEmpty()) {
            body.addView(Ui.card(this, 16).apply {
                addView(Ui.label(this@DownloadsActivity, "No active or queued downloads.", 13.5f, Ui.muted))
            })
        }

        infos.forEach { info ->
            val title = info.tags.firstOrNull { it.startsWith("jrs_title:") }?.removePrefix("jrs_title:")
                ?: info.outputData.getString("title") ?: "Download"
            val pct = info.progress.getInt("percent", if (info.state == WorkInfo.State.SUCCEEDED) 100 else 0)
            val received = info.progress.getLong("received", 0L)
            val total = info.progress.getLong("total", 0L)
            val speedBps = info.progress.getLong("speedBps", 0L)
            val statusLabel = info.progress.getString("status").orEmpty()

            val card = Ui.card(this, 14)
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val labels = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setPadding(0, 0, Ui.dp(this@DownloadsActivity, 8f), 0)
            }
            labels.addView(Ui.label(this, title, 14f, Ui.ink, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })

            val detailParts = mutableListOf<String>()
            val statusColor: Int
            when (info.state) {
                WorkInfo.State.ENQUEUED -> {
                    detailParts.add(if (CourseCache.isWifiOnly(this)) "Waiting for Wi-Fi" else "Starting…")
                    statusColor = Ui.muted
                }
                WorkInfo.State.RUNNING -> {
                    detailParts.add(if (statusLabel.isNotBlank()) statusLabel else "Downloading")
                    if (received > 0L) {
                        detailParts.add(
                            if (total > 0L) "${AppConfig.formatBytes(received)} / ${AppConfig.formatBytes(total)}"
                            else AppConfig.formatBytes(received)
                        )
                    }
                    if (speedBps > 0L) detailParts.add("${AppConfig.formatBytes(speedBps)}/s")
                    statusColor = Ui.blue
                }
                WorkInfo.State.SUCCEEDED -> {
                    val savedSize = info.outputData.getLong("sizeBytes", 0L)
                    detailParts.add("Saved offline")
                    if (savedSize > 0L) detailParts.add(AppConfig.formatBytes(savedSize))
                    statusColor = Ui.green
                }
                WorkInfo.State.FAILED -> {
                    detailParts.add("Failed • ${info.outputData.getString("error") ?: "Tap Resume"}")
                    statusColor = Ui.danger
                }
                WorkInfo.State.CANCELLED -> {
                    detailParts.add("Paused / Cancelled (saved parts kept)")
                    statusColor = Ui.amber
                }
                else -> {
                    detailParts.add(info.state.name)
                    statusColor = Ui.muted
                }
            }
            labels.addView(Ui.label(this, detailParts.joinToString("  •  "), 11.5f, statusColor).apply {
                setPadding(0, Ui.dp(this@DownloadsActivity, 3f), 0, 0)
            })
            topRow.addView(labels)

            if (info.state == WorkInfo.State.RUNNING || info.state == WorkInfo.State.ENQUEUED) {
                topRow.addView(Ui.outlinedAction(this, "Pause", Ui.amber, Ui.line) {
                    workManager.cancelWorkById(info.id)
                })
            } else if (info.state == WorkInfo.State.FAILED || info.state == WorkInfo.State.CANCELLED) {
                val retryUrl = info.tags.firstOrNull { it.startsWith("jrs_url:") }?.removePrefix("jrs_url:")
                if (!retryUrl.isNullOrBlank()) {
                    val retryToken = info.tags.firstOrNull { it.startsWith("jrs_token:") }?.removePrefix("jrs_token:").orEmpty()
                    val retryFile = info.tags.firstOrNull { it.startsWith("jrs_file:") }?.removePrefix("jrs_file:") ?: "download.bin"
                    val retryPdf = info.tags.firstOrNull { it.startsWith("jrs_pdf:") }?.removePrefix("jrs_pdf:")?.toBooleanStrictOrNull() ?: false
                    topRow.addView(Ui.action(this, "Resume", Ui.blue) {
                        retryDownload(retryUrl, retryToken, title, retryFile, retryPdf)
                    })
                }
            }
            card.addView(topRow)

            if (info.state == WorkInfo.State.RUNNING || info.state == WorkInfo.State.SUCCEEDED) {
                val barRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, Ui.dp(this@DownloadsActivity, 10f), 0, 0)
                }
                val pb = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = pct.coerceIn(0, 100)
                    isIndeterminate = info.state == WorkInfo.State.RUNNING && pct == 0 && total <= 0L
                    layoutParams = LinearLayout.LayoutParams(0, Ui.dp(this@DownloadsActivity, 6f), 1f)
                }
                Ui.tintProgressBar(
                    pb,
                    if (info.state == WorkInfo.State.SUCCEEDED) Ui.green else Ui.blue,
                    Ui.line
                )
                barRow.addView(pb)
                barRow.addView(Ui.hSpace(this, 8))
                barRow.addView(Ui.label(this, "${pct.coerceIn(0, 100)}%", 11.5f, Ui.inkSecondary, bold = true))
                card.addView(barRow)
            }

            body.addView(card)
            body.addView(Ui.space(this, 9))
        }

        // Saved Offline Files Section
        body.addView(Ui.space(this, 16))
        body.addView(Ui.label(this, "Saved files", 16f, Ui.ink, bold = true))
        body.addView(Ui.space(this, 10))

        if (files.isEmpty()) {
            body.addView(Ui.card(this, 16).apply {
                addView(Ui.label(this@DownloadsActivity, "No downloaded files yet.", 13.5f, Ui.muted))
            })
        }

        files.forEach { file ->
            val pdf = file.extension.equals("pdf", true)
            val title = file.nameWithoutExtension.replace('_', ' ')
            val card = Ui.card(this, 14).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            card.addView(
                Ui.iconBox(
                    this,
                    if (pdf) "▤" else "▶",
                    if (pdf) Ui.plumSoft else Ui.blueSoft,
                    if (pdf) Ui.plum else Ui.blue,
                    44f
                )
            )
            val labels = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(Ui.dp(this@DownloadsActivity, 12f), 0, Ui.dp(this@DownloadsActivity, 8f), 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                isClickable = true
                setOnClickListener {
                    if (pdf) {
                        startActivity(
                            Intent(this@DownloadsActivity, PdfActivity::class.java)
                                .putExtra("localPath", file.absolutePath)
                                .putExtra("title", title)
                        )
                    } else {
                        startActivity(
                            Intent(this@DownloadsActivity, PlayerActivity::class.java)
                                .putExtra("url", "file://${file.absolutePath}")
                                .putExtra("title", title)
                        )
                    }
                }
            }
            labels.addView(Ui.label(this, title, 14f, Ui.ink, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            val sizeText = AppConfig.formatBytes(file.length())
            val typeText = if (pdf) "PDF" else "Video"
            val dateText = dateFmt.format(Date(file.lastModified()))
            labels.addView(Ui.label(this, "$sizeText  •  $typeText  •  $dateText", 12f, Ui.muted).apply {
                setPadding(0, Ui.dp(this@DownloadsActivity, 2f), 0, 0)
            })
            card.addView(labels)

            card.addView(Ui.outlinedAction(this, "Delete", Ui.danger, Ui.line) {
                AlertDialog.Builder(this)
                    .setTitle("Delete download?")
                    .setMessage("Remove \"$title\" ($sizeText) from offline storage?")
                    .setPositiveButton("Delete") { _, _ ->
                        if (!file.delete()) {
                            Toast.makeText(this, "Could not delete file", Toast.LENGTH_SHORT).show()
                        } else {
                            render(lastWorkInfos)
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            })

            body.addView(card)
            body.addView(Ui.space(this, 9))
        }
    }
}