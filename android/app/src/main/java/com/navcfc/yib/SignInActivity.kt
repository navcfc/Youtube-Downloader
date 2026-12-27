package com.navcfc.yib

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

/** Sign in to YouTube or X in a WebView, then save its cookies for yt-dlp. */
class SignInActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var site: Cookies.Site

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        site = runCatching { Cookies.Site.valueOf(intent.getStringExtra(EXTRA_SITE) ?: "") }.getOrDefault(Cookies.Site.YOUTUBE)
        title = "Sign in to ${site.label}"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val done = MaterialButton(this).apply {
            text = getString(R.string.sign_in_done)
            setOnClickListener { save() }
        }
        val pad = (12 * resources.displayMetrics.density).toInt()
        root.setPadding(pad, pad, pad, 0)
        root.addView(done, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
                    request?.url?.scheme?.startsWith("http") != true
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })

        web.loadUrl(
            if (site == Cookies.Site.X) "https://x.com/i/flow/login"
            else "https://accounts.google.com/ServiceLogin?service=youtube&continue=" +
                "https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3D%252F"
        )
    }

    private fun save() {
        val signedIn = Cookies.saveFromWebView(this, site, web.settings.userAgentString ?: "")
        val msg = if (signedIn) "Signed in. Downloads will use this ${site.label} session."
        else "You don't look signed in to ${site.label} yet. Finish signing in first."
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        if (signedIn) finish()
    }

    companion object {
        const val EXTRA_SITE = "site"
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
