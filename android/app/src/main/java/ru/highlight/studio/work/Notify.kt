package ru.highlight.studio.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import ru.highlight.studio.R

private const val CHANNEL = "processing"

/** Переводит задачу в foreground-режим с уведомлением о реальном этапе. */
suspend fun CoroutineWorker.showProgress(id: Int, title: String, stage: String, progress: Float) {
    val c: Context = applicationContext
    val nm = c.getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel(CHANNEL, "Обработка видео", NotificationManager.IMPORTANCE_LOW))
    val n = NotificationCompat.Builder(c, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat)
        .setContentTitle(title)
        .setContentText(stage)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setProgress(100, (progress * 100).toInt(), progress <= 0f)
        .build()
    val type = when {
        Build.VERSION.SDK_INT >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        else -> 0
    }
    // Система может запретить запуск foreground из фона — тогда задача продолжится без уведомления.
    runCatching { setForeground(ForegroundInfo(id, n, type)) }
}
