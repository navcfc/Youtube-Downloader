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

    /** Returns how many youtube.com cookies were saved and whether they look signed in. */
    fun saveFromWebView(ctx: Context, userAgent: String): Pair<Int, Boolean> {
        val cm = CookieManager.getInstance()
        cm.flush()
        val raw = cm.getCookie("https://www.youtube.com") ?: ""
        val expiry = System.currentTimeMillis() / 1000 + 365L * 86400
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        var count = 0
        var signedIn = false
        for (part in raw.split(";")) {
            val c = part.trim()
            val i = c.indexOf('=')
            if (i <= 0) continue
            val name = c.substring(0, i)
            val value = c.substring(i + 1)
            if (name == "SAPISID" || name == "__Secure-3PAPISID" || name == "LOGIN_INFO") signedIn = true
            sb.append(listOf(".youtube.com", "TRUE", "/", "TRUE", expiry.toString(), name, value).joinToString("\t"))
                .append("\n")
            count++
        }
        if (count > 0) {
            file(ctx).writeText(sb.toString())
            ctx.prefs().edit().putString("cookieUserAgent", userAgent).putString("cookieSource", "signin").apply()
        }
        return count to signedIn
    }

    fun importFile(ctx: Context, uri: Uri): Boolean {
        val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return false
        if (!text.contains("\t")) return false
        val body = if (text.startsWith("# Netscape") || text.startsWith("# HTTP")) text else "# Netscape HTTP Cookie File\n$text"
        file(ctx).writeText(body)
        ctx.prefs().edit().remove("cookieUserAgent").putString("cookieSource", "file").apply()
        return true
    }

    fun clear(ctx: Context) {
        file(ctx).delete()
        ctx.prefs().edit().remove("cookieUserAgent").remove("cookieSource").apply()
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
