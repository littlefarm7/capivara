package app.capivara

import android.content.Context
import android.os.Environment
import android.system.Os
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Prepara os motores embutidos no APK e sobe o servidor Rust uma única vez por processo.
 *
 * - youtubedl-android descompacta Python 3 + yt-dlp e as bibliotecas do ffmpeg;
 * - ffmpeg, ffprobe e QuickJS são executáveis empacotados como .so em nativeLibraryDir
 *   (a única pasta onde o Android permite executar); criamos atalhos com os nomes
 *   que o yt-dlp espera (bin/ffmpeg, bin/ffprobe, bin/qjs).
 */
object Engine {
    private const val TAG = "Capivara"

    @Volatile var port = 0
        private set
    @Volatile var token = ""
        private set
    lateinit var dataDir: File
        private set

    val baseUrl get() = "http://127.0.0.1:$port"

    @Synchronized
    fun ensureStarted(ctx: Context): Int {
        if (port > 0) return port
        val app = ctx.applicationContext
        YoutubeDL.getInstance().init(app)
        FFmpeg.getInstance().init(app)

        val nativeDir = File(app.applicationInfo.nativeLibraryDir)
        val ydl = File(app.noBackupFilesDir, "youtubedl-android")
        val pythonDir = File(ydl, "packages/python")
        val ffmpegDir = File(ydl, "packages/ffmpeg")
        val bundledYtdlp = File(ydl, "yt-dlp/yt-dlp")

        dataDir = File(app.filesDir, "capivara").apply { mkdirs() }
        val bin = File(dataDir, "bin").apply { mkdirs() }
        link(File(nativeDir, "libffmpeg.so"), File(bin, "ffmpeg"))
        link(File(nativeDir, "libffprobe.so"), File(bin, "ffprobe"))
        link(File(nativeDir, "libqjs.so"), File(bin, "qjs"))

        val home = File(dataDir, "home").apply { mkdirs() }
        val env = JSONObject()
            .put("LD_LIBRARY_PATH", "${pythonDir.absolutePath}/usr/lib:${ffmpegDir.absolutePath}/usr/lib")
            .put("SSL_CERT_FILE", "${pythonDir.absolutePath}/usr/etc/tls/cert.pem")
            .put("PYTHONHOME", "${pythonDir.absolutePath}/usr")
            .put("HOME", home.absolutePath)
            .put("TMPDIR", app.cacheDir.absolutePath)
            .put("PATH", "${bin.absolutePath}:${nativeDir.absolutePath}:" + (System.getenv("PATH") ?: "/system/bin"))

        token = UUID.randomUUID().toString().replace("-", "")
        val cfg = JSONObject()
            .put("data", dataDir.absolutePath)
            .put("output", outputDir(app).absolutePath)
            .put("token", token)
            .put("python", File(nativeDir, "libpython.so").absolutePath)
            .put("ytdlp", bundledYtdlp.absolutePath)
            .put("env", env)
        val p = Native.start(cfg.toString(), NativeHost(app))
        if (p <= 0) throw IllegalStateException(Native.lastError())
        port = p
        Log.i(TAG, "servidor em $baseUrl")
        return p
    }

    private fun link(target: File, link: File) {
        try {
            if (link.exists() || isSymlink(link)) {
                if (link.canonicalPath == target.canonicalPath) return
                link.delete()
            }
            Os.symlink(target.absolutePath, link.absolutePath)
        } catch (e: Exception) {
            Log.w(TAG, "symlink $link: $e")
        }
    }

    private fun isSymlink(f: File) = try {
        android.system.Os.lstat(f.absolutePath); true
    } catch (_: Exception) { false }

    /** Download/Capivara (público); se não der para escrever lá, a pasta do app. */
    fun outputDir(ctx: Context): File {
        @Suppress("DEPRECATION")
        val pub = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Capivara")
        if (canWrite(pub)) return pub
        val own = File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir, "Capivara")
        own.mkdirs()
        return own
    }

    private fun canWrite(dir: File): Boolean = try {
        dir.mkdirs()
        val t = File(dir, ".capivara-teste")
        t.writeText("ok")
        t.delete()
        true
    } catch (_: Exception) { false }

    /** GET/POST simples na API local (com a senha). */
    fun api(path: String, method: String = "GET", body: String? = null): String {
        val c = URL(baseUrl + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 3000
        c.readTimeout = 15000
        c.setRequestProperty("x-capivara-token", token)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("content-type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        return try {
            c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
