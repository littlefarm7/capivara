package app.capivara

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/** Recebe os avisos do núcleo Rust (chamado via JNI de threads do servidor). */
class NativeHost(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())

    /** Arquivo pronto: avisa a galeria/players (MediaStore). */
    fun onFileReady(path: String) {
        MediaScannerConnection.scanFile(ctx, arrayOf(path), null, null)
    }

    fun onOpenFile(path: String, share: Boolean) {
        main.post { openFile(ctx, File(path), share) }
    }

    fun onQuit() {
        main.post {
            ctx.stopService(Intent(ctx, JobsService::class.java))
            MainActivity.current?.finishAndRemoveTask()
        }
    }

    companion object {
        fun mime(f: File): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())
                ?: when (f.extension.lowercase()) {
                    "srt", "vtt" -> "text/plain"
                    "opus" -> "audio/ogg"
                    "mkv" -> "video/x-matroska"
                    else -> "application/octet-stream"
                }

        fun openFile(ctx: Context, f: File, share: Boolean) {
            if (!f.exists()) {
                Toast.makeText(ctx, "Arquivo não existe mais", Toast.LENGTH_SHORT).show()
                return
            }
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
            val type = mime(f)
            val intent = if (share) {
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    f.name,
                )
            } else {
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                ctx.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(ctx, "Nenhum app abre esse tipo de arquivo", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
