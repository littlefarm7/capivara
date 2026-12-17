package app.capivara

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class MainActivity : Activity() {
    companion object {
        /** Activity visível (para "Sair" no app). */
        @Volatile var current: MainActivity? = null
        private const val REQ_FILES = 10
        private const val REQ_LOGIN = 11
        private const val REQ_PERMS = 12
        private val URL_RE = Regex("""https?://[^\s<>"']+""")
    }

    private lateinit var web: WebView
    private lateinit var loading: View
    private lateinit var loadingText: TextView
    private var filePick: ValueCallback<Array<Uri>>? = null
    private var pageReady = false
    private var pendingUrl: String? = null

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        val root = FrameLayout(this)
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        loading = buildLoading()
        root.addView(loading, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            setSupportZoom(false)
        }
        web.setBackgroundColor(Color.parseColor("#FFF4D6"))
        web.addJavascriptInterface(Bridge(), "CapivaraAndroid")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                if (u.host == "127.0.0.1") return false
                // Links externos (vídeo original, ?t=) abrem no app/navegador certo.
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) } catch (_: Exception) {}
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                loading.visibility = View.GONE
                pendingUrl?.let { sendUrlToPage(it) }
                pendingUrl = null
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                filePick?.onReceiveValue(null)
                filePick = cb
                val i = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                return try {
                    startActivityForResult(Intent.createChooser(i, "Escolha áudio ou vídeo"), REQ_FILES); true
                } catch (_: Exception) { filePick = null; false }
            }
        }

        askPermissions()
        handleIntent(intent)
        startEngine()
    }

    private fun buildLoading(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#FFF4D6"))
            setPadding(64, 64, 64, 64)
        }
        val title = TextView(this).apply {
            text = "🦫 Capivara"
            textSize = 30f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
        }
        loadingText = TextView(this).apply {
            text = getString(R.string.preparing)
            textSize = 15f
            setTextColor(Color.DKGRAY)
            gravity = Gravity.CENTER
            setPadding(0, 24, 0, 24)
        }
        box.addView(title, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        box.addView(loadingText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        box.addView(ProgressBar(this), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        return box
    }

    private fun startEngine() {
        if (Engine.port <= 0 && !File(noBackupFilesDir, "youtubedl-android/packages/python").exists()) {
            loadingText.text = getString(R.string.preparing_first)
        }
        Thread {
            try {
                Engine.ensureStarted(this)
                runOnUiThread { loadUi() }
            } catch (e: Throwable) {
                runOnUiThread {
                    loadingText.text = "Não consegui iniciar o Capivara:\n\n${e.message}"
                }
            }
        }.start()
    }

    private fun loadUi() {
        val base = Engine.baseUrl
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setCookie(base, "capivara_token=${Engine.token}; Path=/")
        cm.flush()
        pageReady = false
        web.loadUrl("$base/")
    }

    // ───────────── links e arquivos compartilhados de outros apps ─────────────

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val stream: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (stream != null && (intent.type?.startsWith("audio/") == true || intent.type?.startsWith("video/") == true)) {
            uploadForTranscription(stream)
            return
        }
        val text = listOfNotNull(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT)).joinToString(" ")
        val url = URL_RE.find(text)?.value ?: return
        if (pageReady) sendUrlToPage(url) else pendingUrl = url
    }

    private fun sendUrlToPage(url: String) {
        web.evaluateJavascript("window.capivaraShared && capivaraShared(${JSONObject.quote(url)})", null)
    }

    /** Arquivo de áudio/vídeo vindo do "Compartilhar": envia direto para transcrição. */
    private fun uploadForTranscription(uri: Uri) {
        Toast.makeText(this, "Enviando para transcrição…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                Engine.ensureStarted(this)
                val name = displayName(uri) ?: "arquivo"
                val boundary = "----capivara" + UUID.randomUUID().toString().replace("-", "")
                val c = URL(Engine.baseUrl + "/api/transcribe/upload").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.setChunkedStreamingMode(256 * 1024)
                c.setRequestProperty("x-capivara-token", Engine.token)
                c.setRequestProperty("content-type", "multipart/form-data; boundary=$boundary")
                c.outputStream.use { out ->
                    val safe = name.replace("\"", "_")
                    out.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$safe\"\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray())
                    contentResolver.openInputStream(uri)?.use { it.copyTo(out, 256 * 1024) }
                    out.write("\r\n--$boundary--\r\n".toByteArray())
                }
                val ok = c.responseCode in 200..299
                c.disconnect()
                if (ok) JobsService.start(this)
                runOnUiThread {
                    Toast.makeText(this, if (ok) "Transcrevendo — acompanhe na fila" else "Não consegui enviar o arquivo", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "Erro: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun displayName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (_: Exception) { null }

    // ───────────── ponte com a interface (window.CapivaraAndroid) ─────────────

    inner class Bridge {
        /** Uma tarefa começou: liga o serviço que mantém o app vivo em segundo plano. */
        @JavascriptInterface
        fun jobStarted() = JobsService.start(this@MainActivity)

        @JavascriptInterface
        fun clipboard(): String {
            val cm = getSystemService(ClipboardManager::class.java)
            return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString() ?: ""
        }

        /** Abre a tela de login do site; o resultado volta em capivaraCookies(path). */
        @JavascriptInterface
        fun login(site: String) = runOnUiThread {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(this@MainActivity, LoginActivity::class.java).putExtra(LoginActivity.EXTRA_SITE, site), REQ_LOGIN)
        }

        /** Apaga as sessões salvas (cookies) de todos os sites. */
        @JavascriptInterface
        fun logoutAll() = runOnUiThread {
            CookieManager.getInstance().removeAllCookies {
                LoginActivity.cookiesFile().delete()
                CookieManager.getInstance().setCookie(Engine.baseUrl, "capivara_token=${Engine.token}; Path=/")
                web.evaluateJavascript("window.capivaraCookies && capivaraCookies('')", null)
            }
        }

        @JavascriptInterface
        fun openUrl(url: String) = runOnUiThread {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {}
        }

        @JavascriptInterface
        fun version(): String = BuildConfig.VERSION_NAME
    }

    // ───────────── resultados e permissões ─────────────

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_FILES -> {
                val uris = mutableListOf<Uri>()
                data?.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris += cd.getItemAt(i).uri }
                if (uris.isEmpty()) data?.data?.let { uris += it }
                filePick?.onReceiveValue(if (resultCode == RESULT_OK && uris.isNotEmpty()) uris.toTypedArray() else null)
                filePick = null
            }
            REQ_LOGIN -> {
                val path = data?.getStringExtra(LoginActivity.RESULT_PATH)
                if (resultCode == RESULT_OK && path != null) {
                    web.evaluateJavascript("window.capivaraCookies && capivaraCookies(${JSONObject.quote(path)})", null)
                } else {
                    Toast.makeText(this, "Login não concluído", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun askPermissions() {
        val want = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            want += Manifest.permission.POST_NOTIFICATIONS
        }
        if (Build.VERSION.SDK_INT <= 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            want += Manifest.permission.WRITE_EXTERNAL_STORAGE
        }
        if (want.isNotEmpty()) requestPermissions(want.toTypedArray(), REQ_PERMS)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Fecha diálogos da interface primeiro; senão manda o app para o fundo (tarefas continuam).
        web.evaluateJavascript("window.capivaraBack ? capivaraBack() : false") { r ->
            if (r != "true") moveTaskToBack(true)
        }
    }

    override fun onDestroy() {
        if (current === this) current = null
        web.destroy()
        super.onDestroy()
    }
}
