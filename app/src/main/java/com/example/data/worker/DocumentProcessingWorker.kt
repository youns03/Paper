package com.example.data.worker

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
import com.example.core.prefs.UserPreferencesRepository
import com.example.data.ai.AndroidNetworkMonitor
import com.example.data.ai.GeminiDocumentAiRepository
import com.example.data.ai.GeminiNetworkPolicy
import com.example.data.local.AppDatabase
import com.example.data.repository.ProjectRepository
import com.example.domain.model.ProjectDocument
import com.example.domain.model.StageId
import com.example.domain.model.StageStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * Runs a document pipeline outside the ViewModel process lifetime.
 *
 * The source PDF and the latest ProjectDocument checkpoint are persisted before work is enqueued.
 * A WorkManager retry reloads the document from Room and resumes at the first incomplete stage.
 */
class DocumentProcessingWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val KEY_PROJECT_ID = "project_id"
        const val KEY_IS_BUILT_IN_SAMPLE = "is_built_in_sample"
        const val KEY_START_STAGE = "start_stage"
        const val KEY_FORCE_START_STAGE = "force_start_stage"
        const val KEY_ERROR = "processing_error"
        const val KEY_PROGRESS_STAGE = "progress_stage"
        const val KEY_PROGRESS_MESSAGE = "progress_message"
        const val KEY_PROGRESS_COMPLETED_PAGES = "progress_completed_pages"
        const val KEY_PROGRESS_TOTAL_PAGES = "progress_total_pages"
        const val KEY_PROGRESS_FRACTION = "progress_fraction"

        const val TAG = "paper-document-processing"
        private const val MAX_TRANSIENT_RETRIES = 8

        internal fun isRetryableFailure(message: String): Boolean {
            val normalized = message.lowercase()
            val permanent = listOf(
                "تم بلوغ حصة gemini",
                "مفتاح gemini غير صالح",
                "لا يملك صلاحية",
                "رفض gemini الطلب (400)",
                "النموذج المطلوب غير متاح",
                "invalid api key",
                "permission denied",
                "daily quota",
                "غير مشمول في النسخة المجانية",
                "بدون فاتورة",
                "limit: 0",
                "تتجدد الحصة يوميًا",
                "أهلية الموقع",
                "user location is not supported",
                "failed_precondition"
            )
            if (permanent.any { normalized.contains(it) }) return false

            val transient = listOf(
                "تعذّر الوصول إلى gemini",
                "تعذّر الوصول إلى خادم google",
                "فشل تحليل اسم النطاق",
                "لا يوجد اتصال فعّال بالإنترنت",
                "انتهت مهلة الاتصال",
                "انتهت مهلة استجابة",
                "انقطع الاتصال أثناء",
                "طلبات gemini كثيرة",
                "خدمة gemini مشغولة",
                "خادم gemini مشغول",
                "temporarily unavailable",
                "unable to resolve host",
                "no address associated with hostname",
                "sockettimeout",
                "socketexception",
                "connectexception",
                "failed to connect",
                "connection reset",
                "connection shutdown",
                "network is unreachable",
                "no route to host",
                "econnreset",
                "timed out",
                "http 429",
                "http 500",
                "http 502",
                "http 503",
                "http 504"
            )
            return transient.any { normalized.contains(it) }
        }
        private const val CHANNEL_ID = "paper_document_processing"
        private const val NOTIFICATION_ID_BASE = 4300

        fun uniqueWorkName(projectId: String): String = "paper-processing-$projectId"
    }

    override suspend fun doWork(): Result {
        val projectId = inputData.getString(KEY_PROJECT_ID)?.takeIf { it.isNotBlank() }
            ?: return Result.failure(workDataOf(KEY_ERROR to "معرّف المشروع غير موجود."))

        val database = AppDatabase.getInstance(applicationContext)
        val preferences = UserPreferencesRepository(applicationContext).prefsFlow.first()
        val networkMonitor = AndroidNetworkMonitor(applicationContext)
        val aiRepository = GeminiDocumentAiRepository(
            apiKeyProvider = { preferences.geminiApiKey },
            modelProvider = { preferences.geminiModel },
            freeTierModeProvider = { preferences.geminiFreeTierMode },
            isNetworkAvailable = { networkMonitor.isCurrentlyOnline() }
        )
        val repository = ProjectRepository(applicationContext, database.projectDao(), aiRepository)
        var document: ProjectDocument = repository.loadDocument(projectId)
            ?: run {
                networkMonitor.dispose()
                return Result.failure(workDataOf(KEY_ERROR to "تعذّر العثور على نسخة المشروع المحفوظة."))
            }

        val requestedStart = inputData.getString(KEY_START_STAGE)
            ?.let { name -> runCatching { StageId.valueOf(name) }.getOrNull() }
        val forceStartStage = inputData.getBoolean(KEY_FORCE_START_STAGE, false)
        val startFrom = if (runAttemptCount == 0 && forceStartStage && requestedStart != null) {
            requestedStart
        } else {
            nextIncompleteStage(document)
        } ?: run {
            networkMonitor.dispose()
            return Result.success()
        }

        return try {
            setForeground(createForegroundInfo(projectId))
            val result = repository.runPipeline(
                initialDoc = document,
                isBuiltInSample = inputData.getBoolean(KEY_IS_BUILT_IN_SAMPLE, false),
                startFromStage = startFrom
            ) { progressDocument ->
                val activeStage = progressDocument.stages.firstOrNull { it.status == StageStatus.RUNNING }
                setProgressAsync(
                    workDataOf(
                        KEY_PROGRESS_STAGE to (activeStage?.id?.name ?: ""),
                        KEY_PROGRESS_COMPLETED_PAGES to progressDocument.pages.count { it.ocrCompleted },
                        KEY_PROGRESS_TOTAL_PAGES to progressDocument.pages.size,
                        KEY_PROGRESS_FRACTION to (activeStage?.progress ?: 0f),
                        KEY_PROGRESS_MESSAGE to (activeStage?.message ?: "")
                    )
                )
            }

            val failedStage = result.stages.firstOrNull { it.status == StageStatus.FAILED }
            if (failedStage != null) {
                val failureMessage = failedStage.errorDetail?.takeIf { it.isNotBlank() }
                    ?: failedStage.message.ifBlank { "فشلت معالجة المستند." }
                val shouldRetry = runAttemptCount < MAX_TRANSIENT_RETRIES && isRetryableFailure(failureMessage)
                if (shouldRetry) {
                    val waitMessage = "بانتظار استقرار الاتصال بـ Google — ستُستأنف تلقائيًا " +
                        "(محاولة ${runAttemptCount + 1}/$MAX_TRANSIENT_RETRIES). جميع الصفحات المكتملة محفوظة."
                    val waitingDoc = result.copy(
                        stages = result.stages.map { stage ->
                            if (stage.id == failedStage.id) {
                                stage.copy(
                                    status = StageStatus.RUNNING,
                                    message = waitMessage,
                                    errorDetail = failureMessage
                                )
                            } else stage
                        }
                    )
                    repository.saveDocument(waitingDoc, status = "PROCESSING")
                    setProgressAsync(
                        workDataOf(
                            KEY_PROGRESS_STAGE to failedStage.id.name,
                            KEY_PROGRESS_COMPLETED_PAGES to waitingDoc.pages.count { it.ocrCompleted },
                            KEY_PROGRESS_TOTAL_PAGES to waitingDoc.pages.size,
                            KEY_PROGRESS_FRACTION to failedStage.progress,
                            KEY_PROGRESS_MESSAGE to waitMessage
                        )
                    )
                    Result.retry()
                } else {
                    Result.failure(workDataOf(KEY_ERROR to failureMessage))
                }
            } else {
                Result.success(
                    workDataOf(
                        KEY_PROJECT_ID to projectId,
                        KEY_PROGRESS_TOTAL_PAGES to result.pages.size
                    )
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val latest = repository.loadDocument(projectId) ?: document
            val failedStageId = latest.stages.firstOrNull { it.status == StageStatus.RUNNING }?.id
                ?: startFrom
            val classified = GeminiNetworkPolicy.classifyThrowable(error, preferences.geminiApiKey)
            val shouldRetry = runAttemptCount < MAX_TRANSIENT_RETRIES &&
                (classified.retryable || isRetryableFailure(classified.userMessageAr))
            val updatedDoc = latest.copy(
                stages = latest.stages.map { stage ->
                    if (stage.id == failedStageId) stage.copy(
                        status = if (shouldRetry) StageStatus.RUNNING else StageStatus.FAILED,
                        message = if (shouldRetry) {
                            "بانتظار استقرار الاتصال بـ Google — ستُستأنف تلقائيًا " +
                                "(محاولة ${runAttemptCount + 1}/$MAX_TRANSIENT_RETRIES). جميع الصفحات المكتملة محفوظة."
                        } else {
                            "توقفت المعالجة. يمكنك استئنافها من هذه المرحلة دون فقدان الصفحات المكتملة."
                        },
                        errorDetail = classified.userMessageAr
                    ) else stage
                }
            )
            repository.saveDocument(updatedDoc, status = if (shouldRetry) "PROCESSING" else "ERROR")
            if (shouldRetry) {
                Result.retry()
            } else {
                Result.failure(workDataOf(KEY_ERROR to classified.userMessageAr))
            }
        } finally {
            networkMonitor.dispose()
        }
    }

    private fun nextIncompleteStage(document: ProjectDocument): StageId? =
        StageId.entries.firstOrNull { id ->
            val state = document.stages.firstOrNull { it.id == id }?.status ?: StageStatus.PENDING
            state != StageStatus.COMPLETED && state != StageStatus.SKIPPED
        }

    private fun createForegroundInfo(projectId: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "معالجة المستندات",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("ورق ستوديو")
            .setContentText("جارٍ معالجة المستند وحفظ التقدم على الجهاز…")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                NotificationCompat.Action(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "إيقاف",
                    androidx.work.WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
                )
            )
            .build()
        val notificationId = NOTIFICATION_ID_BASE + (projectId.hashCode().and(0x3FFF))
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }
}
