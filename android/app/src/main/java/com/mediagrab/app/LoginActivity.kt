package com.mediagrab.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.mediagrab.app.data.MediaGrabPrefs
import com.mediagrab.app.databinding.ActivityLoginBinding

/**
 * In-app browser for signing in to one site (desktop equivalent:
 * AccountsDialog opening Edge/Chrome via Playwright).
 * The user signs in here; tapping "Save session" exports the WebView's
 * cookies to a Netscape cookies.txt in app-private storage for yt-dlp.
 */
class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private lateinit var site: AccountSite
    private val handler = Handler(Looper.getMainLooper())
    private var loginDetected = false
    private var autoSaveScheduled = false

    private val poller = object : Runnable {
        override fun run() {
            checkLogin()
            handler.postDelayed(this, 2000)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val key = intent.getStringExtra(EXTRA_SITE_KEY)
        site = Accounts.siteByKey(key) ?: run {
            Toast.makeText(this, "Unknown site", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        binding.tvLoginTitle.text = "Sign in to ${site.displayName}"
        binding.tvLoginStatus.text =
            "Opening ${site.displayName}… sign in there, then tap Save session."

        val webView = binding.webView
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        try { cm.setAcceptThirdPartyCookies(webView, true) } catch (e: Exception) { }

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            // A normal Chrome mobile UA - several sites reject the default WebView UA.
            userAgentString = "Mozilla/5.0 (Linux; Android 13; Pixel 7) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.progressLogin.progress = newProgress
                binding.progressLogin.visibility =
                    if (newProgress >= 100) View.GONE else View.VISIBLE
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                checkLogin()
            }
        }

        binding.btnSaveSession.setOnClickListener { saveSession() }
        binding.btnCloseLogin.setOnClickListener { finish() }

        webView.loadUrl(site.loginUrl)
        handler.postDelayed(poller, 2000)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val webView = binding.webView
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    private fun checkLogin() {
        if (loginDetected) return
        try {
            val cookies = Accounts.collectCookies(site)
            if (Accounts.hasAuthCookie(site, cookies)) {
                loginDetected = true
                if (MediaGrabPrefs.autoSaveLogin(this) && !autoSaveScheduled) {
                    autoSaveScheduled = true
                    binding.tvLoginStatus.text =
                        "Login detected for ${site.displayName}. Saving automatically in a moment - or tap Save session now."
                    // Settle delay: an auth cookie can appear a beat before the
                    // login fully completes (2FA/redirects). Re-check, then save.
                    handler.postDelayed({
                        try {
                            val settled = Accounts.collectCookies(site)
                            if (Accounts.hasAuthCookie(site, settled)) saveSession(auto = true)
                        } catch (e: Exception) { }
                    }, 3000)
                } else {
                    binding.tvLoginStatus.text =
                        "Login detected for ${site.displayName}. Finish signing in, then tap Save session."
                }
            }
        } catch (e: Exception) { }
    }

    private fun saveSession(auto: Boolean = false) {
        try {
            val count = Accounts.saveSession(this, site)
            if (count == 0) {
                Toast.makeText(
                    this,
                    "No cookies found yet. Sign in first, then tap Save session again.",
                    Toast.LENGTH_LONG
                ).show()
                return
            }
            Toast.makeText(
                this,
                if (auto) "${site.displayName} session saved automatically ($count cookies)."
                else "${site.displayName} session saved ($count cookies).",
                Toast.LENGTH_LONG
            ).show()
            finish()
        } catch (e: Exception) {
            Toast.makeText(this, "Could not save session: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_SITE_KEY = "site_key"
    }
}
