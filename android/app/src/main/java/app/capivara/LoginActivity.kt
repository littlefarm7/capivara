package app.capivara

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.io.File

/**
 * Login dentro do app (Instagram, TikTok, Facebook, X…). Ao concluir, os cookies
 * da WebView viram um cookies.txt que o yt-dlp usa para Stories, Reels privados etc.
 * Nada sai do aparelho.
 */
class LoginActivity : Activity() {
    companion object {
        const val EXTRA_SITE = "site"
        const val RESULT_PATH = "path"

        val SITES = mapOf(
            "instagram" to ("Instagram" to "https://www.instagram.com/accounts/login/"),
            "tiktok" to ("TikTok" to "https://www.tiktok.com/login"),
            "facebook" to ("Facebook" to "https://m.facebook.com/login/"),
            "x" to ("X / Twitter" to "https://x.com/i/flow/login"),
            "youtube" to ("YouTube" to "https://accounts.google.com/ServiceLogin?service=youtube&continue=https://m.youtube.com/"),
            "reddit" to ("Reddit" to "https://www.reddit.com/login/"),
        )

        /** Domínios exportados para o cookies.txt (um arquivo serve para todos os sites). */
        private val DOMAINS = listOf(
            "instagram.com", "tiktok.com", "facebook.com", "x.com", "twitter.com",
            "youtube.com", "google.com", "reddit.com", "vimeo.com", "threads.net",
        )

        fun cookiesFile(): File = File(Engine.dataDir, "cookies.txt")

        /** Grava os cookies da WebView no formato Netscape (o que o yt-dlp lê). */
        fun exportCookies(): Pair<File, Int> {
            val cm = CookieManager.getInstance()
            cm.flush()
            val far = System.currentTimeMillis() / 1000 + 365L * 24 * 3600
            val seen = HashSet<String>()
            val lines = StringBuilder("# Netscape HTTP Cookie File\n# Gerado pelo Capivara\n\n")
            var n = 0
            for (d in DOMAINS) {
                for (host in listOf("https://www.$d", "https://$d", "https://m.$d")) {
                    val raw = cm.getCookie(host) ?: continue
                    for (kv in raw.split(';')) {
                        val i = kv.indexOf('=')
                        if (i <= 0) continue
                        val name = kv.substring(0, i).trim()
                        val value = kv.substring(i + 1).trim()
                        if (!seen.add("$d|$name")) continue
                        lines.append(".$d\tTRUE\t/\tTRUE\t$far\t$name\t$value\n")
                        n++
                    }
                }
            }
            val f = cookiesFile()
            f.writeText(lines.toString())
            return f to n
        }
    }

    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val key = intent.getStringExtra(EXTRA_SITE) ?: "instagram"
        val (label, url) = SITES[key] ?: SITES.getValue("instagram")

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#FFD23F"))
            setPadding(24, 16, 16, 16)
        }
        val title = TextView(this).apply {
            text = "Entre no $label e toque em Concluir"
            setTextColor(Color.BLACK)
            textSize = 15f
        }
        val done = Button(this).apply {
            text = "Concluir ✓"
            setOnClickListener { finishWithCookies() }
        }
        bar.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(done, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }

        web = WebView(this)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // Sem o marcador "wv", vários sites tratam como navegador comum.
            userAgentString = userAgentString.replace("; wv", "").replace(Regex("Version/\\S+ "), "")
        }
        web.webViewClient = WebViewClient()
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, p: Int) {
                progress.progress = p
                progress.visibility = if (p >= 100) android.view.View.GONE else android.view.View.VISIBLE
            }
        }
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(progress, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
        web.loadUrl(url)
    }

    private fun finishWithCookies() {
        val (f, n) = exportCookies()
        setResult(if (n > 0) RESULT_OK else RESULT_CANCELED, Intent().putExtra(RESULT_PATH, f.absolutePath))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else finishWithCookies()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }
}
