package moe.rukamori.archivetune.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Ação "Tentar de novo" da notificação de falhas: reenfileira, de uma vez, todos os downloads
 * FLAC que falharam (cada falha guarda os dados de entrada no outputData do worker).
 */
class FlacRetryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val wm = WorkManager.getInstance(app)
                val failed =
                    wm.getWorkInfosByTagFlow(FlacDownloader.TAG).first()
                        .filter { it.state == WorkInfo.State.FAILED }
                val nm = NotificationManagerCompat.from(app)
                failed.forEach { info ->
                    val out = info.outputData
                    val songId = out.getString("songId") ?: return@forEach
                    val title = out.getString("title") ?: return@forEach
                    nm.cancel(title.hashCode())
                    FlacDownloader.downloadFlac(
                        context = app,
                        songId = songId,
                        title = title,
                        artist = out.getString("artist").orEmpty(),
                        album = out.getString("album").orEmpty(),
                    )
                }
                nm.cancel(FlacDownloadWorker.FAILED_SUMMARY_ID)
            } finally {
                pending.finish()
            }
        }
    }
}
