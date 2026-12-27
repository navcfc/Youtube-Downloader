package com.navcfc.yib

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Locale

data class Job(
    val url: String,
    val video: Boolean,
    val subs: Boolean,
    val audio: Boolean,
    val notes: Boolean,
    val clip: ClipRange?,
    val fastClip: Boolean,
    val quality: Int,
)

/**
 * Port of the desktop workflow: subtitles -> audio -> MP4 -> notes, with optional clip range.
 * Files are built in app storage, then copied to Download/YouTube Insight Builder.
 */
object JobRunner {
    data class State(
        val log: String = "",
        val progress: Int = 0,
        val progressText: String = "Progress: 0%",
        val status: String = "Ready",
        val running: Boolean = false,
    )

    private class Cancelled : Exception()
    private class StepFailed(msg: String) : Exception(msg)

    private const val PROCESS_ID = "yib-job"
    private const val MAX_LOG = 120_000

    /** Handed from the activity to the service. */
    @Volatile var pending: Job? = null

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private val logBuf = StringBuilder()
    @Volatile private var cancelRequested = false
    @Volatile private var ffmpegProc: Process? = null
    private var progressBase = 0.0
    private var progressRange = 100.0
    private var lastProgressLog = 0L

    val formatSelectors = listOf(
        "bv*[height<=1080][vcodec^=avc1]+ba[acodec^=mp4a]/bv*[height<=1080][vcodec^=avc1]+ba/" +
            "bv*[height<=1080]+ba/b[height<=1080][ext=mp4]/b[height<=1080]",
        "bv*[height<=720][vcodec^=avc1]+ba[acodec^=mp4a]/bv*[height<=720][vcodec^=avc1]+ba/" +
            "bv*[height<=720]+ba/b[height<=720][ext=mp4]/b[height<=720]",
        "bv*+ba/b",
    )

    // ------------------------------------------------------------------ state helpers

    fun log(text: String) {
        synchronized(logBuf) {
            logBuf.append(text)
            if (logBuf.length > MAX_LOG) logBuf.delete(0, logBuf.length - MAX_LOG * 3 / 4)
            val snapshot = logBuf.toString()
            _state.update { it.copy(log = snapshot) }
        }
    }

    private fun setProgress(pct: Double, text: String? = null) {
        val p = pct.coerceIn(0.0, 100.0)
        _state.update {
            it.copy(progress = p.toInt(), progressText = text ?: String.format(Locale.US, "Progress: %.1f%%", p))
        }
    }

    private fun setStatus(s: String) = _state.update { it.copy(status = s) }

    private fun begin(): Boolean {
        synchronized(this) {
            if (_state.value.running) return false
            cancelRequested = false
            xSyndication = false
            synchronized(logBuf) { logBuf.setLength(0) }
            _state.value = State(running = true, status = "Running...")
            return true
        }
    }

    private fun end(status: String) = _state.update { it.copy(running = false, status = status) }

    fun cancel() {
        if (!_state.value.running) return
        cancelRequested = true
        setStatus("Cancelling...")
        try { YoutubeDL.getInstance().destroyProcessById(PROCESS_ID) } catch (_: Exception) {}
        ffmpegProc?.destroy()
    }

    // ------------------------------------------------------------------ tools

    private fun ensureInit(ctx: Context) {
        val dir = File(ctx.noBackupFilesDir, "youtubedl-android/packages/python")
        if (!dir.exists()) log("First run: unpacking yt-dlp and ffmpeg (takes a few seconds)...\n")
        try {
            YoutubeDL.getInstance().init(ctx.applicationContext)
            FFmpeg.getInstance().init(ctx.applicationContext)
        } catch (e: Exception) {
            throw StepFailed("Could not start yt-dlp: ${e.message}")
        }
    }

    private fun updateYtDlp(ctx: Context) {
        log("Updating yt-dlp...\n")
        try {
            val status = YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext, YoutubeDL.UpdateChannel.STABLE)
            log(if (status == YoutubeDL.UpdateStatus.DONE) "  yt-dlp updated.\n" else "  yt-dlp is already up to date.\n")
            ctx.prefs().edit().putLong("lastYtDlpUpdate", System.currentTimeMillis()).apply()
        } catch (e: Exception) {
            log("  Update failed: ${e.message}\n")
        }
        log("yt-dlp version: ${ytDlpVersion(ctx) ?: "unknown"}\n")
    }

    /** "Update yt-dlp" button. */
    fun runToolsUpdate(ctx: Context) {
        if (!begin()) return
        try {
            ensureInit(ctx)
            updateYtDlp(ctx)
            setProgress(100.0, "Tools ready")
            end("Tools ready")
        } catch (e: StepFailed) {
            log("${e.message}\n")
            end("Stopped with an error")
        }
    }

    fun ytDlpVersion(ctx: Context): String? = try {
        YoutubeDL.getInstance().versionName(ctx.applicationContext)?.removePrefix("yt-dlp")?.trim()
    } catch (_: Exception) {
        null
    }

    private fun handleLine(pct: Float, line: String) {
        if (line.isBlank()) return
        val isProgress = line.contains("[download]") && pct >= 0 && line.contains("%")
        if (isProgress) {
            setProgress(progressBase + progressRange * pct / 100.0)
            val now = System.currentTimeMillis()
            if (now - lastProgressLog < 1500 && !line.contains("100%")) return
            lastProgressLog = now
        }
        log(line.trimEnd() + "\n")
    }

    private val xUrl = Regex("^https?://([a-z0-9-]+\\.)?(x|twitter)\\.com/", RegexOption.IGNORE_CASE)

    /** X now often refuses yt-dlp's anonymous (guest token) API; its public embed API still works. */
    @Volatile private var xSyndication = false

    private fun ytdlp(url: String, args: List<String>, check: Boolean = true): Boolean {
        if (cancelRequested) throw Cancelled()
        val isX = xUrl.containsMatchIn(url)
        val req = YoutubeDLRequest(url)
        req.addCommands(args)
        if (isX && xSyndication) req.addCommands(listOf("--extractor-args", "twitter:api=syndication"))
        return try {
            val resp = YoutubeDL.getInstance().execute(req, PROCESS_ID) { pct, _, line -> handleLine(pct, line) }
            if (resp.err.isNotBlank()) log(resp.err.trimEnd() + "\n")
            true
        } catch (e: YoutubeDL.CanceledException) {
            throw Cancelled()
        } catch (e: YoutubeDLException) {
            if (cancelRequested) throw Cancelled()
            val msg = (e.message ?: e.toString()).trimEnd()
            log(msg + "\n")
            if (isX && !xSyndication && msg.contains("[twitter]")) {
                xSyndication = true
                log("X refused the anonymous request. Retrying through X's public embed API...\n")
                return ytdlp(url, args, check)
            }
            if (check) throw StepFailed("Step failed.")
            false
        } catch (e: InterruptedException) {
            throw Cancelled()
        }
    }

    private fun ffmpeg(ctx: Context, args: List<String>): Int {
        if (cancelRequested) throw Cancelled()
        val bin = File(ctx.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val pkgs = File(ctx.noBackupFilesDir, "youtubedl-android/packages")
        val pb = ProcessBuilder(listOf(bin.absolutePath) + args).redirectErrorStream(true)
        pb.environment()["LD_LIBRARY_PATH"] = "${pkgs.absolutePath}/ffmpeg/usr/lib:${pkgs.absolutePath}/python/usr/lib"
        pb.environment()["TMPDIR"] = ctx.cacheDir.absolutePath
        val p = pb.start()
        ffmpegProc = p
        p.inputStream.bufferedReader().forEachLine { if (it.isNotBlank()) log(it.trimEnd() + "\n") }
        val code = p.waitFor()
        ffmpegProc = null
        if (cancelRequested) throw Cancelled()
        return code
    }

    private fun stage(name: String, weights: List<Pair<String, Int>>, msg: String) {
        val total = weights.sumOf { it.second }.toDouble()
        var base = 0.0
        for ((n, w) in weights) {
            if (n == name) {
                progressBase = base
                progressRange = w / total * 96
                setProgress(base, msg)
                setStatus(msg)
                return
            }
            base += w / total * 96
        }
    }

    private fun newest(dir: File, exts: Set<String>): File? =
        dir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") && it.extension.lowercase() in exts }
            ?.maxByOrNull { it.lastModified() }

    // ------------------------------------------------------------------ workflow

    fun run(ctx: Context, job: Job) {
        if (!begin()) return
        val workDir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "jobs/${System.currentTimeMillis()}")
        workDir.mkdirs()
        var finalStatus = "Finished"
        var ok = false
        try {
            log("URL: ${job.url}\nSaving to: Download/$OUTPUT_SUBFOLDER\n")
            job.clip?.let { log("Clip: ${it.display} (MP4/audio only; subtitles stay full-length)\n") }
            log("\n")
            workflow(ctx, job, workDir)
            if (job.notes) {
                setStatus("Building notes...")
                generateNotes(job, workDir)
            }
            ok = true
        } catch (e: Cancelled) {
            finalStatus = "Cancelled"
            log("\nCancelled.\n")
        } catch (e: StepFailed) {
            finalStatus = "Stopped with an error"
            log("\n${e.message}\n")
            explainErrors()
        } catch (e: Exception) {
            finalStatus = "Stopped with an error"
            log("\nUnexpected error: ${android.util.Log.getStackTraceString(e)}\n")
        }
        // Save whatever finished, even after an error.
        exportAll(ctx, workDir)
        workDir.deleteRecursively()
        if (ok) setProgress(100.0, "Progress: 100.0%")
        end(finalStatus)
    }

    private fun exportAll(ctx: Context, workDir: File) {
        val skip = setOf("part", "ytdl", "temp", "tmp", "txt-record")
        val files = workDir.listFiles()?.filter {
            it.isFile && it.length() > 0 && it.extension.lowercase() !in skip && !it.name.endsWith(".part")
        }.orEmpty()
        if (files.isEmpty()) return
        log("\n")
        for (f in files.sortedBy { it.name }) {
            try {
                log("Saved: ${Storage.export(ctx, f)}\n")
            } catch (e: Exception) {
                log("Could not save ${f.name}: ${e.message}\n")
            }
        }
    }

    private fun workflow(ctx: Context, job: Job, outdir: File) {
        ensureInit(ctx)
        val prefs = ctx.prefs()
        if (System.currentTimeMillis() - prefs.getLong("lastYtDlpUpdate", 0) > 24L * 3600 * 1000) {
            log("Checking for a yt-dlp update (once a day)...\n")
            updateYtDlp(ctx)
        } else {
            log("yt-dlp version: ${ytDlpVersion(ctx) ?: "unknown"}\n")
        }

        val name = "%(title).150B [%(id)s].%(ext)s"
        val common = mutableListOf(
            "--newline", "--no-playlist", "--continue", "--no-mtime",
            "--retries", "10", "--fragment-retries", "10", "--file-access-retries", "5",
            "--retry-sleep", "http:exp=1:20", "--retry-sleep", "fragment:exp=1:20",
            "--concurrent-fragments", "4", "--encoding", "utf-8",
        )
        if (Cookies.present(ctx)) {
            log("Using saved sign-in cookies.\n")
            common += listOf("--cookies", Cookies.file(ctx).absolutePath)
            prefs.getString("cookieUserAgent", null)?.takeIf { it.isNotBlank() }?.let {
                common += listOf("--add-header", "User-Agent:$it")
            }
        }

        val subs = job.subs || job.notes
        val weights = mutableListOf<Pair<String, Int>>()
        if (subs) weights += "subtitles" to 8
        if (job.audio) weights += "audio" to 38
        if (job.video) weights += "video" to 50
        if (weights.isEmpty()) weights += "notes" to 1

        val clip = job.clip
        var clipArgs = emptyList<String>()
        var cache: File? = null
        if (clip != null) {
            log("Clip range: ${clip.display}\n")
            if (!job.fastClip) {
                log("Clip method: stream range only (slower; YouTube throttles this).\n")
                clipArgs = listOf(
                    "--download-sections", clip.section, "--force-keyframes-at-cuts",
                    "--downloader-args", "ffmpeg:-hide_banner -nostats -loglevel warning",
                    "-o", "%(title).150B [%(id)s] (clip ${clip.label}).%(ext)s",
                )
            } else {
                log("Clip method: fast (download full file once, cached for 7 days, then trim locally).\n")
                val c = File(ctx.externalCacheDir ?: ctx.cacheDir, "clipcache")
                c.mkdirs()
                c.listFiles()?.forEach {
                    if (it.isFile && System.currentTimeMillis() - it.lastModified() > 7L * 86400 * 1000) it.delete()
                }
                cache = c
            }
        }

        fun trim(src: File, out: File, kind: String) {
            val c = clip!!
            val head = mutableListOf("-hide_banner", "-nostdin", "-nostats", "-loglevel", "error", "-y", "-ss", c.startSecs, "-i", src.absolutePath)
            c.duration?.let { head += listOf("-t", it) }
            val encode = if (kind == "video") listOf(
                "-map", "0:v:0", "-map", "0:a:0?", "-c:v", "libx264", "-preset", "veryfast", "-crf", "18",
                "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", out.absolutePath,
            ) else listOf("-vn", "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", out.absolutePath)
            if (ffmpeg(ctx, head + encode) == 0) return
            log("Re-encode failed; cutting at the nearest keyframes instead (not frame-accurate).\n")
            val copy = if (kind == "video") listOf("-map", "0:v:0", "-map", "0:a:0?", "-c", "copy", "-movflags", "+faststart", out.absolutePath)
            else listOf("-vn", "-c:a", "copy", out.absolutePath)
            if (ffmpeg(ctx, head + copy) != 0) throw StepFailed("Could not trim the clip.")
        }

        fun cachedDownload(extra: List<String>, recordName: String, ext: String): File {
            val dir = cache!!
            val record = File(dir, recordName)
            record.delete()
            ytdlp(job.url, common + listOf("-P", dir.absolutePath, "-o", name, "--no-simulate",
                "--print-to-file", "after_move:filepath", record.absolutePath) + extra)
            val fromRecord = if (record.exists()) record.readLines().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                ?.let { File(it) }?.takeIf { it.exists() } else null
            return fromRecord ?: newest(dir, setOf(ext)) ?: throw StepFailed("Could not find the downloaded file to trim.")
        }

        if (subs) {
            stage("subtitles", weights, "Downloading subtitles")
            log("[1/3] Downloading available subtitles...\n")
            val subArgs = listOf("--write-subs", "--write-auto-subs", "--sub-format", "srt/vtt/best",
                "--convert-subs", "srt", "--skip-download", "-P", outdir.absolutePath, "-o", name)
            var ok = ytdlp(job.url, common + listOf("--sleep-subtitles", "2", "--sub-langs", "en.*,en,ar.*,ar") + subArgs, check = false)
            if (!ok) ok = ytdlp(job.url, common + listOf("--sleep-subtitles", "3", "--sub-langs", "all") + subArgs, check = false)
            if (!ok || newest(outdir, setOf("srt", "vtt")) == null) {
                log("Subtitle download did not produce a file. YouTube may be rate-limiting subtitle fetches.\n")
            }
        }

        if (job.audio) {
            stage("audio", weights, "Downloading audio")
            log("[2/3] Downloading audio...\n")
            if (clip != null && job.fastClip) {
                val src = cachedDownload(listOf("-f", "ba[ext=m4a]/ba", "-x", "--audio-format", "m4a", "--audio-quality", "0"), "last-audio.record", "m4a")
                val out = File(outdir, "${src.nameWithoutExtension} (clip ${clip.label}).m4a")
                log("Trimming audio clip locally...\n")
                trim(src, out, "audio")
                log("Audio clip ready: ${out.name}\n")
            } else {
                ytdlp(job.url, common + listOf("-P", outdir.absolutePath, "-o", name) + clipArgs +
                    listOf("-x", "--audio-format", "m4a", "--audio-quality", "0"))
            }
        }

        if (job.video) {
            stage("video", weights, "Downloading MP4")
            log("[3/3] Downloading MP4...\n")
            val fmt = formatSelectors.getOrElse(job.quality) { formatSelectors[0] }
            if (clip != null && job.fastClip) {
                val src = cachedDownload(listOf("-f", fmt, "--merge-output-format", "mp4"), "last-video.record", "mp4")
                val out = File(outdir, "${src.nameWithoutExtension} (clip ${clip.label}).mp4")
                log("Trimming video clip locally (frame-accurate)...\n")
                trim(src, out, "video")
                log("Clip ready: ${out.name}\n")
            } else {
                ytdlp(job.url, common + listOf("-P", outdir.absolutePath, "-o", name) + clipArgs +
                    listOf("-f", fmt, "--merge-output-format", "mp4"))
            }
        }
        log("Downloads complete.\n")
    }

    private fun generateNotes(job: Job, folder: File) {
        val transcript = newest(folder, setOf("srt", "vtt"))
        if (transcript == null) {
            val audio = newest(folder, setOf("m4a", "mp3", "wav", "aac"))
            val md = StringBuilder("# Transcript Fallback\n\n")
            md.append("Subtitles were not available for this video, or YouTube rate-limited the subtitle download.\n\n")
            md.append(if (audio != null) "Audio file saved alongside this note:\n\n`${audio.name}`\n\n"
            else "No audio file was saved. Run again with Download audio enabled.\n\n")
            md.append("## Next steps\n\n1. Copy the audio to your computer.\n")
            md.append("2. Transcribe it with Whisper in the desktop YouTube Insight Builder, or in DaVinci Resolve with Timeline > Create Subtitles from Audio.\n")
            md.append("3. Run the desktop app's notes step on the exported SRT.\n")
            File(folder, "transcript-fallback-instructions.md").writeText(md.toString())
            log("\nNo transcript was found, so no notes were built. Wrote transcript-fallback-instructions.md\n")
            return
        }
        try {
            val entries = Notes.parseTranscript(transcript.readText())
            if (entries.isEmpty()) {
                log("\nCould not parse timestamped entries from ${transcript.name}.\n")
                return
            }
            val title = transcript.nameWithoutExtension.replace(Regex("\\.[a-zA-Z-]{2,10}$"), "").ifBlank { "video" }
            val notes = File(folder, "$title-insights.md")
            notes.writeText(Notes.build(title, job.url, transcript.name, entries))
            log("\nGenerated notes: ${notes.name}\n")
        } catch (e: Exception) {
            log("\nCould not generate notes: ${e.message}\n")
        }
    }

    private fun explainErrors() {
        val text = synchronized(logBuf) { logBuf.takeLast(20_000).toString() }
        when {
            text.contains("[twitter]") -> log(
                "\nX wouldn't share this post without a login (it may be age-restricted, protected, or X is blocking " +
                    "anonymous access). Tap \"Sign in to X\", then Run again.\n"
            )
            text.contains("Sign in to confirm") || text.contains("not a bot") -> log(
                "\nYouTube wants a signed-in session. Tap \"Sign in to YouTube\" (or import a cookies.txt), then Run again.\n"
            )
            text.contains("page needs to be reloaded") || text.contains("challenge", ignoreCase = true) ||
                text.contains("HTTP Error 403") -> log("\nThis usually means yt-dlp is out of date. Tap \"Update yt-dlp\", then Run again.\n")
            text.contains("HTTP Error 429") -> log("\nYouTube is rate-limiting this connection. Wait a while, sign in, or try another network.\n")
        }
    }
}
