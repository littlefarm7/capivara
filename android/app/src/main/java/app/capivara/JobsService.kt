package app.capivara

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray

/**
 * Mantém o Capivara vivo enquanto há downloads/transcrições rodando (o Android
 * mata apps em segundo plano). Mostra o progresso na notificação e avisa quando
 * cada tarefa termina.
 */
class JobsService : Service() {
    companion object {
        const val CHANNEL_JOBS = "jobs"
        const val CHANNEL_DONE = "done"
        private const val ID_ONGOING = 1

        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, JobsService::class.java))
            } catch (_: Exception) {
                // App em segundo plano no Android 12+: o serviço sobe na próxima vez que abrir.
            }
        }
    }

    @Volatile private var running = false
    private var worker: Thread? = null
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val seenActive = HashMap<String, String>() // id → título
    private var nextDoneId = 100

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this, ID_ONGOING, build("Capivara", "Preparando…", -1),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (!running) {
            running = true
            acquireLocks()
            worker = Thread(::loop, "capivara-jobs").also { it.start() }
        }
        return START_NOT_STICKY
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "capivara:jobs").apply { acquire() }
        @Suppress("DEPRECATION")
        wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "capivara:jobs").apply { acquire() }
    }

    private fun loop() {
        var idle = 0
        val nm = getSystemService(NotificationManager::class.java)
        while (running) {
            try {
                if (Engine.port <= 0) Engine.ensureStarted(this)
                val jobs = JSONArray(Engine.api("/api/jobs"))
                val active = ArrayList<org.json.JSONObject>()
                val now = HashMap<String, String>()
                for (i in 0 until jobs.length()) {
                    val j = jobs.getJSONObject(i)
                    val id = j.getString("id")
                    val st = j.optString("status")
                    val title = j.optString("title").ifBlank { j.optString("url") }.ifBlank { "Tarefa" }
                    if (st == "running" || st == "queued") {
                        active += j
                        now[id] = title
                    } else if (seenActive.containsKey(id) && j.optString("kind") != "setup") {
                        notifyDone(nm, title, st, j.optString("error"))
                    }
                }
                seenActive.clear()
                seenActive.putAll(now)
                if (active.isEmpty()) {
                    if (++idle >= 3) break
                } else {
                    idle = 0
                    nm.notify(ID_ONGOING, ongoing(active))
                }
            } catch (_: Exception) {
                if (++idle >= 10) break
            }
            Thread.sleep(1000)
        }
        running = false
        stopSelf()
    }

    private fun ongoing(active: List<org.json.JSONObject>): Notification {
        val j = active.firstOrNull { it.optString("status") == "running" } ?: active.first()
        val p = j.optDouble("progress", -1.0)
        val title = if (active.size > 1) "Capivara · ${active.size} tarefas" else j.optString("title").ifBlank { "Capivara" }
        val text = listOf(j.optString("stage"), j.optString("speed"), j.optString("eta").let { if (it.isBlank()) "" else "faltam $it" })
            .filter { it.isNotBlank() }.joinToString(" · ")
        return build(title, text, if (p >= 0) (p * 100).toInt() else -1)
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun build(title: String, text: String, progress: Int): Notification =
        NotificationCompat.Builder(this, CHANNEL_JOBS)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp())
            .setProgress(100, progress.coerceAtLeast(0), progress < 0)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    private fun notifyDone(nm: NotificationManager, title: String, status: String, error: String) {
        val (head, body) = when (status) {
            "done" -> "Pronto! 🦫" to title
            "canceled" -> return
            else -> "Deu ruim" to "$title — ${error.lineSequence().firstOrNull().orEmpty()}"
        }
        nm.notify(
            nextDoneId++,
            NotificationCompat.Builder(this, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(head)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(openApp())
                .build(),
        )
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15: limite diário de serviço "dataSync" atingido.
        running = false
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        try { wake?.release() } catch (_: Exception) {}
        try { wifi?.release() } catch (_: Exception) {}
        super.onDestroy()
    }
}
