package com.navcfc.yib

import android.Manifest
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.navcfc.yib.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private var lastLogLength = -1

    private val qualities = listOf("1080p MP4 (H.264)", "720p MP4 (H.264)", "Best available (may be VP9/AV1)")
    private val clipMethods = listOf("Fast – download, trim on phone", "Stream range only – slower")

    private val importCookies = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val ok = try { Cookies.importFile(this, uri) } catch (_: Exception) { false }
        toast(if (ok) "Cookies imported." else "That doesn't look like a cookies.txt (Netscape format) file.")
        refreshCookieStatus()
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        val p = prefs()
        setupSpinner(b.quality, qualities, p.getInt("quality", 0)) { p.edit().putInt("quality", it).apply() }
        setupSpinner(b.clipMethod, clipMethods, p.getInt("clipMethod", 0)) { p.edit().putInt("clipMethod", it).apply() }
        b.cbVideo.isChecked = p.getBoolean("video", true)
        b.cbSubs.isChecked = p.getBoolean("subs", false)
        b.cbAudio.isChecked = p.getBoolean("audio", false)
        b.cbNotes.isChecked = p.getBoolean("notes", false)

        b.paste.setOnClickListener { pasteUrl() }
        b.run.setOnClickListener { start() }
        b.url.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_GO) { start(); true } else false }
        b.clipClear.setOnClickListener { b.clipStart.setText(""); b.clipEnd.setText("") }
        b.signIn.setOnClickListener { openSignIn(Cookies.Site.YOUTUBE) }
        b.signInX.setOnClickListener { openSignIn(Cookies.Site.X) }
        b.importCookies.setOnClickListener { importCookies.launch(arrayOf("text/plain", "*/*")) }
        b.clearCookies.setOnClickListener { Cookies.clear(this); refreshCookieStatus() }
        b.updateTools.setOnClickListener {
            lifecycleScope.launch(Dispatchers.IO) {
                JobRunner.runToolsUpdate(applicationContext)
                withContext(Dispatchers.Main) { refreshVersion() }
            }
        }
        b.cancel.setOnClickListener { JobRunner.cancel() }
        b.copyLogs.setOnClickListener { copyLogs() }
        b.openFolder.setOnClickListener { openDownloads() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                JobRunner.state.collect { render(it) }
            }
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)

        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        refreshCookieStatus()
        refreshVersion()
    }

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val url = Regex("https?://\\S+").find(text)?.value ?: text.trim()
        b.url.setText(url)
        intent.action = null
    }

    private fun setupSpinner(s: Spinner, items: List<String>, selected: Int, onPick: (Int) -> Unit) {
        s.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
        s.setSelection(selected.coerceIn(0, items.size - 1))
        s.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = onPick(position)
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun openSignIn(site: Cookies.Site) {
        startActivity(Intent(this, SignInActivity::class.java).putExtra(SignInActivity.EXTRA_SITE, site.name))
    }

    private fun refreshCookieStatus() {
        val sites = Cookies.signedInLabels(this)
        b.cookieStatus.text = when {
            !Cookies.present(this) ->
                "Not signed in. Only needed if YouTube asks you to confirm you're not a bot, or X won't share a post."
            prefs().getString("cookieSource", "") == "file" -> "Using an imported cookies.txt."
            sites.isNotEmpty() -> "Signed in to ${sites.joinToString(" and ")}."
            else -> "Using saved sign-in cookies."
        }
    }

    private fun refreshVersion() {
        lifecycleScope.launch {
            val v = withContext(Dispatchers.IO) { JobRunner.ytDlpVersion(applicationContext) }
            b.version.text = "App ${BuildConfig.VERSION_NAME}" + (v?.let { " · yt-dlp $it" } ?: "")
        }
    }

    private fun render(s: JobRunner.State) {
        b.progress.setProgressCompat(s.progress, true)
        b.progressText.text = s.progressText
        b.status.text = s.status
        if (s.log.length != lastLogLength) {
            lastLogLength = s.log.length
            b.log.text = if (s.log.length > 30_000) "…" + s.log.takeLast(30_000) else s.log
        }
        val idle = !s.running
        listOf(b.run, b.paste, b.url, b.cbVideo, b.cbSubs, b.cbAudio, b.cbNotes, b.quality, b.clipMethod,
            b.clipStart, b.clipEnd, b.clipClear, b.signIn, b.signInX, b.importCookies, b.clearCookies, b.updateTools)
            .forEach { it.isEnabled = idle }
        b.cancel.isEnabled = s.running
    }

    private fun pasteUrl() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
        if (text.isNullOrEmpty()) toast("There is no text to paste.") else b.url.setText(text)
    }

    private fun start() {
        val url = b.url.text?.toString()?.trim().orEmpty()
        if (url.isEmpty()) return alert("Missing URL", "Paste a video link first.")
        val video = b.cbVideo.isChecked
        val subs = b.cbSubs.isChecked
        val audio = b.cbAudio.isChecked
        val notes = b.cbNotes.isChecked
        if (!(video || subs || audio || notes)) return alert("Nothing selected", "Choose at least one action.")

        val (start, end) = try {
            ClipTime.parse(b.clipStart.text?.toString().orEmpty()) to ClipTime.parse(b.clipEnd.text?.toString().orEmpty())
        } catch (e: ClipError) {
            return alert("Invalid clip time", "\"${e.raw}\" is not a valid time. Use seconds (90), mm:ss (1:30), hh:mm:ss (1:02:03), or 1m30s.")
        }
        if (end != null && end <= (start ?: 0.0)) return alert("Invalid clip time", "The clip end time must be after the start time.")
        val clip = if (start == null && end == null) null else ClipRange(start, end)

        prefs().edit().putBoolean("video", video).putBoolean("subs", subs).putBoolean("audio", audio)
            .putBoolean("notes", notes).apply()

        JobRunner.pending = Job(
            url = url, video = video, subs = subs, audio = audio, notes = notes, clip = clip,
            fastClip = b.clipMethod.selectedItemPosition == 0, quality = b.quality.selectedItemPosition,
        )
        ContextCompat.startForegroundService(this, Intent(this, DownloadService::class.java))
    }

    private fun copyLogs() {
        val text = JobRunner.state.value.log.trim()
        if (text.isEmpty()) return toast("There is nothing to copy.")
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("YouTube Insight Builder log", text))
        toast("Logs copied")
    }

    private fun openDownloads() {
        try {
            startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            toast("Files are in Download/$OUTPUT_SUBFOLDER")
        }
    }

    private fun alert(title: String, msg: String) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton(android.R.string.ok, null).show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
