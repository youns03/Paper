package com.example.data.ocr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.data.local.AppDatabase
import com.example.data.local.InstalledModelEntity

/**
 * Reliable background OCR model downloader powered by WorkManager.
 *
 * - Survives screen navigation, app backgrounding, and process death.
 * - Supports HTTP Range pause & resume via persistent `.part` files.
 * - Reports live progress, downloaded bytes, speed (bytes/sec), and verification stage.
 * - Never overwrites a valid installed model on failure.
 */
class ModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val modelId = inputData.getString(KEY_MODEL_ID) ?: return Result.failure()
        val spec = ModelCatalog.byId(modelId) ?: return Result.failure(
            workDataOf(KEY_ERROR to "معرّف النموذج غير معروف: $modelId")
        )

        ensureNotificationChannel()
        val db = AppDatabase.getInstance(applicationContext)
        val modelDao = db.modelDao()
        val storage = ModelStorageManager(applicationContext, modelDao)

        // Already installed and matches manifest version? Skip duplicate download.
        if (storage.isInstalled(spec)) {
            val existing = modelDao.getById(spec.id)
            if (existing?.version == spec.version) {
                return Result.success(workDataOf(KEY_MODEL_ID to spec.id, KEY_PROGRESS to 1f))
            }
        }

        val now = System.currentTimeMillis()
        modelDao.upsert(
            InstalledModelEntity(
                modelId = spec.id,
                version = spec.version,
                source = ModelInstallSource.DOWNLOADED.name,
                installState = InstalledModelState.DOWNLOADING.name,
                localPath = storage.fileFor(spec).absolutePath,
                fileSizeBytes = 0L,
                expectedBytes = spec.expectedSizeBytes,
                downloadedBytes = storage.partialDownloadedBytes(spec),
                sha256 = null,
                runtimeVersion = ModelCatalog.ONNX_RUNTIME_VERSION,
                verifiedAt = 0L,
                errorMessage = null,
                updatedAt = now
            )
        )

        runCatching {
            setForeground(createForegroundInfo(spec.titleAr, 0, indeterminate = true))
        }

        val result = storage.downloadModelResumable(
            spec = spec,
            isCancelled = { isStopped },
            onProgress = { progress, downloadedBytes, speedBytesPerSec ->
                val pct = (progress * 100f).toInt().coerceIn(0, 99)
                setProgressAsync(
                    workDataOf(
                        KEY_MODEL_ID to spec.id,
                        KEY_STATE to InstalledModelState.DOWNLOADING.name,
                        KEY_PROGRESS to progress,
                        KEY_DOWNLOADED_BYTES to downloadedBytes,
                        KEY_SPEED_BPS to speedBytesPerSec
                    )
                )
                runCatching {
                    setForegroundAsync(createForegroundInfo(spec.titleAr, pct, indeterminate = false))
                }
            },
            onVerifying = {
                setProgressAsync(
                    workDataOf(
                        KEY_MODEL_ID to spec.id,
                        KEY_STATE to InstalledModelState.VERIFYING.name,
                        KEY_PROGRESS to 0.99f
                    )
                )
                runCatching {
                    setForegroundAsync(createForegroundInfo("جارٍ التحقق من ${spec.name}…", 99, indeterminate = true))
                }
            }
        )

        return result.fold(
            onSuccess = {
                postCompletionNotification(spec.titleAr, success = true, message = "تم التحقق والتثبيت محليًا وجاهز للعمل دون إنترنت.")
                Result.success(
                    workDataOf(
                        KEY_MODEL_ID to spec.id,
                        KEY_PROGRESS to 1f,
                        KEY_STATE to InstalledModelState.INSTALLED.name
                    )
                )
            },
            onFailure = { error ->
                if (error is ModelStorageManager.InterruptedIOExceptionPause || isStopped) {
                    modelDao.upsert(
                        InstalledModelEntity(
                            modelId = spec.id,
                            version = spec.version,
                            source = ModelInstallSource.DOWNLOADED.name,
                            installState = InstalledModelState.PAUSED.name,
                            localPath = storage.fileFor(spec).absolutePath,
                            fileSizeBytes = 0L,
                            expectedBytes = spec.expectedSizeBytes,
                            downloadedBytes = storage.partialDownloadedBytes(spec),
                            sha256 = null,
                            runtimeVersion = ModelCatalog.ONNX_RUNTIME_VERSION,
                            verifiedAt = 0L,
                            errorMessage = null,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    Result.failure(workDataOf(KEY_MODEL_ID to spec.id, KEY_STATE to InstalledModelState.PAUSED.name))
                } else {
                    val msg = error.localizedMessage ?: "تعذّر تنزيل النموذج أو التحقق منه."
                    modelDao.upsert(
                        InstalledModelEntity(
                            modelId = spec.id,
                            version = spec.version,
                            source = ModelInstallSource.DOWNLOADED.name,
                            installState = InstalledModelState.FAILED.name,
                            localPath = storage.fileFor(spec).absolutePath,
                            fileSizeBytes = 0L,
                            expectedBytes = spec.expectedSizeBytes,
                            downloadedBytes = storage.partialDownloadedBytes(spec),
                            sha256 = null,
                            runtimeVersion = ModelCatalog.ONNX_RUNTIME_VERSION,
                            verifiedAt = 0L,
                            errorMessage = msg,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    postCompletionNotification(spec.titleAr, success = false, message = msg)
                    Result.failure(
                        workDataOf(
                            KEY_MODEL_ID to spec.id,
                            KEY_STATE to InstalledModelState.FAILED.name,
                            KEY_ERROR to msg
                        )
                    )
                }
            }
        )
    }

    private fun createForegroundInfo(title: String, percent: Int, indeterminate: Boolean): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Paper — تنزيل نموذج OCR")
            .setContentText(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, indeterminate)
            .build()
        val id = notificationIdFor(inputData.getString(KEY_MODEL_ID).orEmpty())
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, notification)
        }
    }

    private fun postCompletionNotification(title: String, success: Boolean, message: String) {
        runCatching {
            val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
            val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(
                    if (success) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error
                )
                .setContentTitle(if (success) "اكتمل تثبيت النموذج" else "تعذّر تنزيل النموذج")
                .setContentText("$title — $message")
                .setAutoCancel(true)
                .build()
            nm.notify(notificationIdFor(title) + 1000, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "تنزيلات نماذج OCR",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "إشعارات تقدم واكتمال تنزيل نماذج التعرّف الضوئي المحلية."
                    }
                )
            }
        }
    }

    private fun notificationIdFor(key: String): Int = 4200 + (key.hashCode() and 0x3FF)

    companion object {
        const val CHANNEL_ID = "paper_model_downloads"
        const val KEY_MODEL_ID = "model_id"
        const val KEY_STATE = "state"
        const val KEY_PROGRESS = "progress"
        const val KEY_DOWNLOADED_BYTES = "downloaded_bytes"
        const val KEY_SPEED_BPS = "speed_bps"
        const val KEY_ERROR = "error"
        const val WORK_TAG = "paper_model_download"

        fun uniqueWorkName(modelId: String): String = "model_download_$modelId"
    }
}
