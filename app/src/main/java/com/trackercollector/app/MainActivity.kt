package com.trackercollector.app

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.provider.Settings
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.trackercollector.app.core.ParsedRow
import com.trackercollector.app.core.TableParser
import com.trackercollector.app.data.Record
import com.trackercollector.app.data.RecordDb
import com.trackercollector.app.databinding.ActivityMainBinding
import com.trackercollector.app.databinding.DialogRecordBinding
import com.trackercollector.app.databinding.ViewNavItemBinding
import com.trackercollector.app.ui.InfoDialogs
import com.trackercollector.app.export.ExportType
import com.trackercollector.app.export.ExportUi
import com.trackercollector.app.ui.setupLightBars
import com.trackercollector.app.ocr.OcrProcessor
import com.trackercollector.app.ui.RecordAdapter
import com.trackercollector.app.update.UpdateChecker
import com.trackercollector.app.update.UpdateDownloader
import com.trackercollector.app.update.UpdateInfo
import com.trackercollector.app.update.UpdateNotifier
import com.trackercollector.app.update.UpdateWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var db: RecordDb
    private lateinit var ocr: OcrProcessor
    private val adapter = RecordAdapter { showEditDialog(it) }
    private var records: List<Record> = emptyList()

    private val scanLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { res: ActivityResult ->
        if (res.resultCode == Activity.RESULT_OK) {
            val result = GmsDocumentScanningResult.fromActivityResultIntent(res.data)
            val uris = result?.pages?.map { it.imageUri }.orEmpty()
            if (uris.isNotEmpty()) processImages(uris)
        }
    }

    private val galleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> -> if (uris.isNotEmpty()) processImages(uris) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        setupLightBars(b.root, b.bottomPanel)
        db = RecordDb(this)
        ocr = OcrProcessor(this)

        b.recycler.layoutManager = LinearLayoutManager(this)
        b.recycler.adapter = adapter

        b.btnAdd.setOnClickListener { showEditDialog(null) }
        b.btnMore.setOnClickListener { v -> showMoreMenu(v) }
        b.btnScan.setOnClickListener { startScanner() }

        setupNav(b.navGallery, "Gallery", R.drawable.ic_gallery, R.drawable.bg_tile_green, R.color.tile_green_icon) {
            galleryLauncher.launch("image/*")
        }
        setupNav(b.navPreview, "Preview", R.drawable.ic_preview, R.drawable.bg_tile_amber, R.color.tile_amber_icon) {
            openPreview(ExportType.EXCEL)
        }
        setupNav(b.navExcel, "Excel", R.drawable.ic_table, R.drawable.bg_tile_green, R.color.excel) {
            ExportUi.run(this, records, ExportType.EXCEL, b.root, ::setBusy)
        }
        setupNav(b.navWord, "Word", R.drawable.ic_doc, R.drawable.bg_tile_blue, R.color.word) {
            ExportUi.run(this, records, ExportType.WORD, b.root, ::setBusy)
        }
        b.edtSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = render()
        })

        reload()
        handleShareIntent(intent)
        if (savedInstanceState == null && App.firstTutorial(this)) InfoDialogs.tutorial(this)

        // ---- updates
        UpdateWorker.schedule(this)
        ContextCompat.registerReceiver(
            this, downloadDone, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), ContextCompat.RECEIVER_EXPORTED
        )
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (intent.getBooleanExtra(UpdateNotifier.EXTRA_SHOW_UPDATE, false)) checkForUpdate(manual = true)
    }

    private var lastAutoCheck = 0L

    override fun onResume() {
        super.onResume()
        // Check every time the app comes to the front (at most every 10 minutes).
        val now = System.currentTimeMillis()
        if (now - lastAutoCheck > 10 * 60_000L) {
            lastAutoCheck = now
            checkForUpdate(manual = false)
        }
    }

    // ------------------------------------------------------------------ updates

    private var pendingUpdate: UpdateInfo? = null
    private var updateDialogShown = false

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val u = pendingUpdate
        if (ok && u != null) startUpdateDownload(u) else if (!ok) snack("Storage permission is needed to save the update")
    }

    private val downloadDone = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val id = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (id == -1L || id != UpdateChecker.downloadId(c)) return
            val uri = UpdateDownloader.finishedUri(c, id)
            if (uri == null) { snack("Update download failed. Try again."); return }
            installUpdate(uri)
        }
    }

    private fun checkForUpdate(manual: Boolean) {
        if (manual) snack("Checking for updates…")
        lifecycleScope.launch {
            val latest = UpdateChecker.latest()
            if (latest == null) {
                if (manual) snack("Could not check for updates. Check your internet connection.")
                return@launch
            }
            if (latest.versionCode <= UpdateChecker.installedCode(this@MainActivity)) {
                if (manual) {
                    info("You're up to date", "Tracker Collector v${latest.versionName} is the latest version." +
                        if (!UpdateNotifier.enabled(this@MainActivity)) "\n\nNote: notifications are off for this app, so future update alerts will not appear." else "")
                }
                return@launch
            }
            if (!UpdateChecker.wasNotified(this@MainActivity, latest.tag) &&
                UpdateNotifier.notifyAvailable(this@MainActivity, latest)
            ) UpdateChecker.markNotified(this@MainActivity, latest.tag)
            showUpdateDialog(latest)
        }
    }

    private fun showUpdateDialog(u: UpdateInfo) {
        if (updateDialogShown || isFinishing) return
        updateDialogShown = true
        val installed = packageManager.getPackageInfo(packageName, 0).versionName
        // Release body = commit message; show its first line as "What's new".
        val notes = u.notes.lines().firstOrNull { it.isNotBlank() }?.let { "What's new: $it" }.orEmpty()
        MaterialAlertDialogBuilder(this)
            .setTitle("Update available")
            .setMessage(
                "Version ${u.versionName} is ready (you have $installed).\n\n" +
                    (if (notes.isNotBlank()) "$notes\n\n" else "") +
                    "It will be saved in Download/${UpdateDownloader.FOLDER} and then installed."
            )
            .setPositiveButton("Download") { _, _ -> startUpdateDownload(u) }
            .setNegativeButton("Later", null)
            .setOnDismissListener {
                updateDialogShown = false
                if (!UpdateNotifier.enabled(this)) askEnableNotifications()
            }
            .show()
    }

    private var askedNotif = false

    /** Update notifications are off — offer to open this app's notification settings. */
    private fun askEnableNotifications() {
        if (askedNotif || isFinishing) return
        askedNotif = true
        MaterialAlertDialogBuilder(this)
            .setTitle("Turn on notifications")
            .setMessage("Notifications are off for Tracker Collector, so update alerts cannot appear. Turn them on to get notified when a new version is released.")
            .setPositiveButton("Turn on") { _, _ ->
                if (Build.VERSION.SDK_INT >= 33 && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                    !notifAskedBefore()
                ) {
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun notifAskedBefore(): Boolean {
        val p = getSharedPreferences("updates", MODE_PRIVATE)
        val asked = p.getBoolean("notif_asked", false)
        p.edit().putBoolean("notif_asked", true).apply()
        return asked
    }

    private fun startUpdateDownload(u: UpdateInfo) {
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingUpdate = u
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        try {
            UpdateDownloader.start(this, u)
            snack("Downloading v${u.versionName} to Download/${UpdateDownloader.FOLDER}…")
        } catch (e: Exception) {
            info("Download failed", e.message ?: e.toString())
        }
    }

    private fun installUpdate(apk: Uri) {
        if (!packageManager.canRequestPackageInstalls()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Allow installing updates")
                .setMessage("The update is saved in Download/${UpdateDownloader.FOLDER}.\n\nTo install it, allow Tracker Collector to install apps, then come back and tap the \"Update downloaded\" notification.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Later", null)
                .show()
            return
        }
        try {
            startActivity(UpdateDownloader.installIntent(apk))
        } catch (e: Exception) {
            snack("Open Download/${UpdateDownloader.FOLDER} to install the update")
        }
    }

    private fun showMoreMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menuInflater.inflate(R.menu.main_menu, menu)
            menu.findItem(R.id.action_dark).isChecked = App.isDark(this@MainActivity)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    R.id.action_add -> showEditDialog(null)
                    R.id.action_clear -> confirmClear()
                    R.id.action_dark -> App.setDark(this@MainActivity, !App.isDark(this@MainActivity))
                    R.id.action_tutorial -> InfoDialogs.tutorial(this@MainActivity)
                    R.id.action_credit -> InfoDialogs.credit(this@MainActivity)
                    R.id.action_version -> InfoDialogs.version(this@MainActivity) { checkForUpdate(manual = true) }
                    R.id.action_about -> InfoDialogs.about(this@MainActivity)
                }
                true
            }
        }.show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
        if (intent.getBooleanExtra(UpdateNotifier.EXTRA_SHOW_UPDATE, false)) checkForUpdate(manual = true)
    }

    override fun onDestroy() {
        try { unregisterReceiver(downloadDone) } catch (_: Exception) {}
        ocr.close()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ scanning

    private fun startScanner() {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(20)
            .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
            // BASE = crop / rotate only, no colour filters or image clean-up after scanning.
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_BASE)
            .build()
        GmsDocumentScanning.getClient(options)
            .getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                scanLauncher.launch(IntentSenderRequest.Builder(sender).build())
            }
            .addOnFailureListener { e ->
                // Scanner needs Google Play services; fall back to picking photos.
                Toast.makeText(this, "Scanner not available (${e.message}). Pick a photo instead.", Toast.LENGTH_LONG).show()
                galleryLauncher.launch("image/*")
            }
    }

    @Suppress("DEPRECATION")
    private fun handleShareIntent(intent: Intent?) {
        intent ?: return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableExtra(Intent.EXTRA_STREAM)
            )
            Intent.ACTION_SEND_MULTIPLE ->
                (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) {
            intent.action = null
            processImages(uris)
        }
    }

    private fun processImages(uris: List<Uri>) {
        showProgress("Reading ${uris.size} page(s)…")
        lifecycleScope.launch {
            val found = ArrayList<ParsedRow>()
            var failed = 0
            uris.forEachIndexed { i, uri ->
                b.txtProgress.text = "Reading page ${i + 1} of ${uris.size}…"
                try {
                    found += ocr.extract(uri)
                } catch (e: Exception) {
                    failed++
                }
            }
            // Split into new rows and duplicates (already saved, or repeated in this scan).
            val seen = HashSet<String>()
            val fresh = ArrayList<ParsedRow>()
            var duplicates = 0
            withContext(Dispatchers.IO) {
                for (r in found) {
                    // Keep whatever was found: a row may lack the mobile, the name or the designation.
                    val m = RecordDb.normalizeMobile(r.mobile).orEmpty()
                    val row = r.copy(mobile = m)
                    if (row.name.isBlank() && row.designation.isBlank() && m.isBlank()) continue
                    val rec = Record(serial = row.serial, name = row.name, designation = row.designation, mobile = m)
                    if (!seen.add(TableParser.dedupeKey(row)) || db.isDuplicate(rec)) duplicates++
                    else fresh += row
                }
            }
            hideProgress()
            when {
                fresh.isEmpty() && duplicates > 0 -> info("No new entries", "All $duplicates entries in this scan are already saved (duplicates skipped).")
                fresh.isEmpty() -> info(
                    "Nothing found",
                    "No names, designations or mobile numbers could be read" + (if (failed > 0) " ($failed page(s) failed)" else "") +
                        ".\n\nTips: keep the page flat, fill the frame with the table, and use good light."
                )
                else -> showReviewDialog(fresh, duplicates)
            }
        }
    }

    private fun showReviewDialog(rows: List<ParsedRow>, duplicates: Int) {
        val labels = rows.map { r ->
            buildString {
                if (r.serial.isNotBlank()) append(r.serial).append(". ")
                append(r.name.ifBlank { "(no name)" })
                append("\n").append(r.designation.ifBlank { "(no designation)" })
                append(" • ").append(r.mobile.ifBlank { "(no mobile)" })
            }
        }.toTypedArray()
        val checked = BooleanArray(rows.size) { true }
        val title = "${rows.size} new found" + if (duplicates > 0) " • $duplicates duplicate skipped" else ""
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                lifecycleScope.launch {
                    var saved = 0
                    withContext(Dispatchers.IO) {
                        rows.forEachIndexed { i, r ->
                            if (checked[i] && db.insert(Record(serial = r.serial, name = r.name, designation = r.designation, mobile = r.mobile))) saved++
                        }
                    }
                    reload()
                    snack("$saved saved. Tap any entry to correct it.")
                }
            }
            .show()
    }

    // ------------------------------------------------------------------ list

    private fun reload() {
        lifecycleScope.launch {
            records = withContext(Dispatchers.IO) { db.all() }
            render()
        }
    }

    private fun render() {
        val q = b.edtSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        val numbered = records.mapIndexed { i, r -> (i + 1) to r }
        val shown = if (q.isEmpty()) numbered else numbered.filter { (_, r) ->
            r.name.lowercase().contains(q) || r.designation.lowercase().contains(q) || r.mobile.contains(q)
        }
        adapter.submit(shown)
        b.txtCount.text = records.size.toString()
        b.txtCountLabel.text = (if (records.size == 1) "record collected" else "records collected") +
            if (q.isNotEmpty()) " · ${shown.size} match" else ""
        b.txtSection.text = if (q.isNotEmpty()) "Search results" else "Collected entries"
        b.emptyBox.visibility = if (records.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showEditDialog(existing: Record?) {
        val d = DialogRecordBinding.inflate(LayoutInflater.from(this))
        existing?.let {
            d.edtName.setText(it.name)
            d.edtDesignation.setText(it.designation)
            d.edtMobile.setText(it.mobile)
            d.edtSerial.setText(it.serial)
        }
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (existing == null) getString(R.string.add_manually) else "Edit entry")
            .setView(d.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
        if (existing != null) builder.setNeutralButton(R.string.delete) { _, _ ->
            db.delete(existing.id); reload(); snack("Deleted")
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val rawMobile = d.edtMobile.text.toString().trim()
                val mobile = if (rawMobile.isEmpty()) "" else RecordDb.normalizeMobile(rawMobile)
                if (mobile == null) {
                    d.edtMobile.error = "Enter a valid 11-digit mobile number (or leave empty)"
                    return@setOnClickListener
                }
                if (mobile.isEmpty() && d.edtName.text.isNullOrBlank() && d.edtDesignation.text.isNullOrBlank()) {
                    d.edtName.error = "Enter a name, designation or mobile number"
                    return@setOnClickListener
                }
                val rec = Record(
                    id = existing?.id ?: 0,
                    serial = d.edtSerial.text.toString().trim(),
                    name = d.edtName.text.toString().trim(),
                    designation = d.edtDesignation.text.toString().trim(),
                    mobile = mobile,
                    createdAt = existing?.createdAt ?: System.currentTimeMillis()
                )
                val ok = if (existing == null) db.insert(rec) else db.update(rec)
                if (!ok) {
                    if (mobile.isEmpty()) d.edtName.error = "This name and designation are already saved"
                    else d.edtMobile.error = "This mobile number is already saved"
                    return@setOnClickListener
                }
                dialog.dismiss()
                reload()
            }
        }
        dialog.show()
    }

    private fun confirmClear() {
        if (records.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Clear all?")
            .setMessage("Delete all ${records.size} collected entries? Export first if you need them.")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton("Delete all") { _, _ -> db.clear(); reload() }
            .show()
    }

    // ------------------------------------------------------------------ preview / export

    private fun openPreview(type: ExportType) {
        if (records.isEmpty()) {
            snack("Nothing to preview yet — scan a document first.")
            return
        }
        startActivity(Intent(this, PreviewActivity::class.java).putExtra(PreviewActivity.EXTRA_TYPE, type.name))
    }

    private fun setupNav(t: ViewNavItemBinding, label: String, icon: Int, bg: Int, tint: Int, onClick: () -> Unit) {
        t.navLabel.text = label
        t.navIcon.setImageResource(icon)
        t.navIcon.setBackgroundResource(bg)
        t.navIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, tint))
        t.root.setOnClickListener { onClick() }
    }

    private fun setBusy(busy: Boolean) {
        if (busy) showProgress("Creating file…") else hideProgress()
    }

    // ------------------------------------------------------------------ helpers

    private fun showProgress(msg: String) {
        b.txtProgress.text = msg
        b.progressBox.visibility = View.VISIBLE
        setButtonsEnabled(false)
    }

    private fun hideProgress() {
        b.progressBox.visibility = View.GONE
        setButtonsEnabled(true)
    }

    private fun setButtonsEnabled(e: Boolean) {
        b.btnScan.isEnabled = e; b.navGallery.root.isEnabled = e
        b.navExcel.root.isEnabled = e; b.navWord.root.isEnabled = e; b.navPreview.root.isEnabled = e
    }

    private fun snack(msg: String) = Snackbar.make(b.root, msg, Snackbar.LENGTH_LONG).show()

    private fun info(title: String, msg: String) {
        MaterialAlertDialogBuilder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
    }
}
