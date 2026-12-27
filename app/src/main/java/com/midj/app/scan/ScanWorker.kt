package com.midj.app.scan

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.midj.app.MiDjApp

/** Escaneo en segundo plano con progreso (pantalla y notificación). */
class ScanWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as MiDjApp
        val folder = app.settings.folderUriNow() ?: return Result.failure(workDataOf(KEY_ERROR to "No hay carpeta elegida"))
        runCatching { setForeground(foregroundInfo(0, 0)) }

        return try {
            val (changed, removed) = app.scanner.scan(Uri.parse(folder)) { done, total ->
                setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total))
                if (done % 50 == 0 || done == total) runCatching { setForeground(foregroundInfo(done, total)) }
            }
            app.classifier.recomputeRulesOnly(null)
            Result.success(workDataOf(KEY_CHANGED to changed, KEY_REMOVED to removed))
        } catch (e: SecurityException) {
            Result.failure(workDataOf(KEY_ERROR to "Sin permiso para la carpeta. Vuelve a elegirla."))
        } catch (e: Exception) {
            Result.failure(workDataOf(KEY_ERROR to (e.message ?: e.javaClass.simpleName)))
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(0, 0)

    private fun foregroundInfo(done: Int, total: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Escaneo de música", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Escaneando música")
            .setContentText(if (total > 0) "$done de $total" else "Buscando archivos…")
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(NOTIF_ID, n)
    }

    companion object {
        const val NAME = "escaneo"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_CHANGED = "changed"
        const val KEY_REMOVED = "removed"
        const val KEY_ERROR = "error"
        private const val CHANNEL = "scan"
        private const val NOTIF_ID = 4201

        fun start(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ScanWorker>().build(),
            )
        }
    }
}
