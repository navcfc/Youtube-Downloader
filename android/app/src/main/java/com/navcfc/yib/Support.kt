package com.navcfc.yib

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import java.io.File

const val OUTPUT_SUBFOLDER = "YouTube Insight Builder"

fun Context.prefs(): SharedPreferences = getSharedPreferences("yib", Context.MODE_PRIVATE)

/** YouTube sign-in cookies, stored as a Netscape cookies.txt that yt-dlp reads with --cookies. */
object Cookies {
    fun file(ctx: Context) = File(ctx.filesDir, "cookies.txt")

    fun present(ctx: Context) = file(ctx).let { it.exists() && it.length() > 0 }

    enum class Site(val url: String, val domain: String, val loginCookies: Set<String>, val label: String) {
        YOUTUBE("https://www.youtube.com", ".youtube.com", setOf("SAPISID", "__Secure-3PAPISID", "LOGIN_INFO"), "YouTube"),
        X("https://x.com", ".x.com", setOf("auth_token"), "X"),
    }

    /**
     * Writes every site's WebView cookies into one cookies.txt (so signing in to X keeps the YouTube
     * session and vice versa). Returns whether [site] now looks signed in.
     */
    fun saveFromWebView(ctx: Context, site: Site, userAgent: String): Boolean {
        val cm = CookieManager.getInstance()
        cm.flush()
        val expiry = System.currentTimeMillis() / 1000 + 365L * 86400
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        val signedIn = mutableSetOf<String>()
        for (s in Site.values()) {
            val raw = cm.getCookie(s.url) ?: continue
            val domains = if (s == Site.X) listOf(".x.com", ".twitter.com") else listOf(s.domain)
            for (part in raw.split(";")) {
                val c = part.trim()
                val i = c.indexOf('=')
                if (i <= 0) continue
                val name = c.substring(0, i)
                val value = c.substring(i + 1)
                if (name in s.loginCookies) signedIn += s.name
                for (d in domains) {
                    sb.append(listOf(d, "TRUE", "/", "TRUE", expiry.toString(), name, value).joinToString("\t")).append("\n")
                }
            }
        }
        if (signedIn.isEmpty()) return false
        file(ctx).writeText(sb.toString())
        ctx.prefs().edit()
            .putString("cookieUserAgent", userAgent)
            .putString("cookieSource", "signin")
            .putStringSet("signedInSites", signedIn)
            .apply()
        return site.name in signedIn
    }

    fun signedInLabels(ctx: Context): List<String> {
        val names = ctx.prefs().getStringSet("signedInSites", emptySet()).orEmpty()
        return Site.values().filter { it.name in names }.map { it.label }
    }

    fun importFile(ctx: Context, uri: Uri): Boolean {
        val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return false
        if (!text.contains("\t")) return false
        val body = if (text.startsWith("# Netscape") || text.startsWith("# HTTP")) text else "# Netscape HTTP Cookie File\n$text"
        file(ctx).writeText(body)
        ctx.prefs().edit().remove("cookieUserAgent").remove("signedInSites").putString("cookieSource", "file").apply()
        return true
    }

    fun clear(ctx: Context) {
        file(ctx).delete()
        ctx.prefs().edit().remove("cookieUserAgent").remove("cookieSource").remove("signedInSites").apply()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }
}

/** Copies finished files into the public Download/YouTube Insight Builder folder. */
object Storage {
    fun mimeFor(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "md" -> "text/markdown"
            "srt" -> "application/x-subrip"
            "vtt" -> "text/vtt"
            "m4a" -> "audio/mp4"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }
    }

    fun export(ctx: Context, file: File): String {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(MediaStore.Downloads.MIME_TYPE, mimeFor(file.name))
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + OUTPUT_SUBFOLDER)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Could not create ${file.name} in Downloads")
        try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
                ?: throw IllegalStateException("Could not write ${file.name}")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        var savedName = file.name
        resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) savedName = c.getString(0) ?: savedName
        }
        return "Download/$OUTPUT_SUBFOLDER/$savedName"
    }
}
