package dev.primecd.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

/**
 * Signs in on a service's own OAuth page (Яндекс, VK) and hands back the access token,
 * which these pages put into the address fragment: `...#access_token=...`.
 */
class TokenLoginActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var done = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val start = intent.getStringExtra(EXTRA_URL) ?: return finish()
        CookieManager.getInstance().setAcceptCookie(true)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.userAgentString = web.settings.userAgentString.replace("; wv", "")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = check(request.url.toString())
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { check(url) }
            override fun onPageFinished(view: WebView, url: String) { check(url) }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
        })
        setContentView(web)
        web.loadUrl(start)
    }

    private fun check(url: String): Boolean {
        val token = tokenIn(url) ?: return false
        if (!done) {
            done = true
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_TOKEN, token))
            finish()
        }
        return true
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_TOKEN = "token"

        fun intent(context: Context, url: String) = Intent(context, TokenLoginActivity::class.java).putExtra(EXTRA_URL, url)

        /** The access token in an OAuth redirect address, if it carries one. */
        fun tokenIn(url: String): String? {
            val fragment = Uri.parse(url).fragment ?: url.substringAfter('#', "")
            return fragment.split('&').firstOrNull { it.startsWith("access_token=") }?.substringAfter('=')
                ?.let(Uri::decode)?.takeIf { it.isNotBlank() }
        }
    }
}
