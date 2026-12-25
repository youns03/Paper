package com.example.data.worker

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.MainActivity
import com.example.core.prefs.OcrProviderMode
import com.example.core.prefs.UserPreferencesRepository
import com.example.data.ai.AndroidNetworkMonitor
import com.example.data.ai.BackendDocumentAiRepository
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
 * Runs a document pipeline outside the ViewModel/Activity lifecycle.
 *
 * The source PDF and the latest ProjectDocument checkpoint are persisted before work is enqueued.
 * All projects share [GLOBAL_QUEUE_NAME] (APPEND_OR_REPLACE) so multiple jobs execute serially
 * instead of competing for the same Free Tier RPM quota or spiking device RAM.
 * A WorkManager retry reloads the document from Room and resumes at the first incomplete stage.
 */
class DocumentProcessingWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private var lastNotificationUpdateMs: Long = 0L
    private var lastNotifiedPages: Int = -1
    private var lastNotifiedStage: String = ""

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

        const val EXTRA_OPEN_PROJECT_ID = "open_project_id"
        const val GLOBAL_QUEUE_NAME = "paper-document-processing-queue"
        const val TAG = "paper-document-processing"
        const val PROJECT_TAG_PREFIX = "paper-project-"
        private const val MAX_TRANSIENT_RETRIES = 8
        private const val CHANNEL_ID = "paper_document_processing"
        private const val NOTIFICATION_ID_BASE = 4300
        private const val RESULT_NOTIFICATION_OFFSET = 10_000
        private const val NOTIFICATION_THROTTLE_MS = 750L

        fun uniqueWorkName(projectId: String): String = "paper-processing-$projectId"
        fun projectTag(projectId: String): String = "$PROJECT_TAG_PREFIX$projectId"

        fun extractProjectIdFromTags(tags: Set<String>): String? =
            tags.firstOrNull { it.startsWith(PROJECT_TAG_PREFIX) }
                ?.removePrefix(PROJECT_TAG_PREFIX)
                ?.takeIf { it.isNotBlank() }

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
                "http 504",
                "تعذّر الاتصال بخادم paper",
                "حدث خطأ شبكي أثناء",
                "انتهت مهلة انتظار اكتمال التحليل على الخادم"
            )
            return transient.any { normalized.contains(it) }
        }
    }

    override suspend fun doWork(): Result {
        val projectId = inputData.getString(KEY_PROJECT_ID)?.takeIf { it.isNotBlank() }
            ?: return Result.failure(workDataOf(KEY_ERROR to "معرّف المشروع غير موجود."))

        val database = AppDatabase.getInstance(applicationContext)
        val preferences = UserPreferencesRepository(applicationContext).prefsFlow.first()
        val networkMonitor = AndroidNetworkMonitor(applicationContext)
        val aiRepository = if (preferences.ocrProviderMode == OcrProviderMode.SELF_HOSTED_BACKEND) {
            BackendDocumentAiRepository(
                baseUrlProvider = { preferences.backendBaseUrl },
                apiTokenProvider = { preferences.backendApiToken }
            )
        } else {
            GeminiDocumentAiRepository(
                apiKeyProvider = { preferences.geminiApiKey },
                modelProvider = { preferences.geminiModel },
                freeTierModeProvider = { preferences.geminiFreeTierMode },
                isNetworkAvailable = { networkMonitor.isCurrentlyOnline() }
            )
        }
        val repository = ProjectRepository(applicationContext, database.projectDao(), aiRepository)
        val document: ProjectDocument = repository.loadDocument(projectId)
            ?: run {
                networkMonitor.dispose()
                return Result.failure(workDataOf(KEY_ERROR to "تعذّر العثور على نسخة المشروع المحفوظة."))
            }

        val docTitle = document.metadata.title.ifBlank { document.metadata.sourceFileName }.ifBlank { "ورق ستوديو" }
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

        ensureNotificationChannel()

        return try {
            val initialCompleted = document.pages.count { it.ocrCompleted }
            val initialTotal = document.pages.size.coerceAtLeast(document.metadata.pageCount)
            setForeground(
                createForegroundInfo(
                    projectId = projectId,
                    title = docTitle,
                    completedPages = initialCompleted,
                    totalPages = initialTotal,
                    contentText = "جارٍ تجهيز ومعالجة المستند وحفظ التقدم…",
                    fraction = if (initialTotal > 0) initialCompleted.toFloat() / initialTotal else -1f
                )
            )
            val result = repository.runPipeline(
                initialDoc = document,
                isBuiltInSample = inputData.getBoolean(KEY_IS_BUILT_IN_SAMPLE, false),
                startFromStage = startFrom
            ) { progressDocument ->
                val activeStage = progressDocument.stages.firstOrNull { it.status == StageStatus.RUNNING }
                val completedPages = progressDocument.pages.count { it.ocrCompleted }
                val totalPages = progressDocument.pages.size.coerceAtLeast(progressDocument.metadata.pageCount)
                val fraction = activeStage?.progress ?: 0f
                val message = activeStage?.message ?: ""
                val stageKey = activeStage?.id?.name ?: ""
                setProgressAsync(
                    workDataOf(
                        KEY_PROGRESS_STAGE to stageKey,
                        KEY_PROGRESS_COMPLETED_PAGES to completedPages,
                        KEY_PROGRESS_TOTAL_PAGES to totalPages,
                        KEY_PROGRESS_FRACTION to fraction,
                        KEY_PROGRESS_MESSAGE to message
                    )
                )
                updateProgressNotification(
                    projectId = projectId,
                    title = docTitle,
                    completedPages = completedPages,
                    totalPages = totalPages,
                    stageKey = stageKey,
                    contentText = message.ifBlank { "جارٍ المعالجة ($completedPages من $totalPages)…" },
                    fraction = if (activeStage?.id == StageId.OCR_LAYOUT && totalPages > 0) {
                        completedPages.toFloat() / totalPages
                    } else {
                        fraction
                    },
                    force = false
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
                    val donePages = waitingDoc.pages.count { it.ocrCompleted }
                    val totalPages = waitingDoc.pages.size.coerceAtLeast(waitingDoc.metadata.pageCount)
                    setProgressAsync(
                        workDataOf(
                            KEY_PROGRESS_STAGE to failedStage.id.name,
                            KEY_PROGRESS_COMPLETED_PAGES to donePages,
                            KEY_PROGRESS_TOTAL_PAGES to totalPages,
                            KEY_PROGRESS_FRACTION to failedStage.progress,
                            KEY_PROGRESS_MESSAGE to waitMessage
                        )
                    )
                    updateProgressNotification(
                        projectId = projectId,
                        title = docTitle,
                        completedPages = donePages,
                        totalPages = totalPages,
                        stageKey = failedStage.id.name,
                        contentText = waitMessage,
                        fraction = if (totalPages > 0) donePages.toFloat() / totalPages else -1f,
                        force = true
                    )
                    Result.retry()
                } else {
                    postCompletionNotification(
                        projectId = projectId,
                        title = docTitle,
                        text = "توقفت المعالجة — يمكنك الاستئناف من آخر صفحة محفوظة.",
                        isError = true
                    )
                    Result.failure(workDataOf(KEY_ERROR to failureMessage))
                }
            } else {
                val totalPages = result.pages.size
                postCompletionNotification(
                    projectId = projectId,
                    title = docTitle,
                    text = "اكتملت معالجة $totalPages صفحة وأصبح المستند جاهزًا للتحرير والتصدير.",
                    isError = false
                )
                Result.success(
                    workDataOf(
                        KEY_PROJECT_ID to projectId,
                        KEY_PROGRESS_TOTAL_PAGES to totalPages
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
                postCompletionNotification(
                    projectId = projectId,
                    title = docTitle,
                    text = "توقفت المعالجة — افتح التطبيق لمراجعة السبب والاستئناف.",
                    isError = true
                )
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

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "معالجة المستندات",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "يعرض تقدّم معالجة ملفات PDF في الخلفية مع إمكانية الإيقاف والعودة للمشروع."
                    setShowBadge(false)
                }
            )
        }
    }

    private fun openProjectPendingIntent(projectId: String): PendingIntent {
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PROJECT_ID, projectId)
        }
        return PendingIntent.getActivity(
            applicationContext,
            projectId.hashCode().and(0xFFFF),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun notificationIdFor(projectId: String): Int =
        NOTIFICATION_ID_BASE + (projectId.hashCode().and(0x3FFF))

    private fun buildOngoingNotification(
        projectId: String,
        title: String,
        completedPages: Int,
        totalPages: Int,
        contentText: String,
        fraction: Float
    ): Notification {
        val progressMax = 100
        val indeterminate = fraction < 0f
        val progressValue = (fraction.coerceIn(0f, 1f) * progressMax).toInt()
        val header = if (totalPages > 0) "$title ($completedPages/$totalPages)" else title

        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(header)
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setContentIntent(openProjectPendingIntent(projectId))
            .setProgress(progressMax, progressValue, indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                NotificationCompat.Action(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "إيقاف",
                    WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
                )
            )
            .build()
    }

    private fun createForegroundInfo(
        projectId: String,
        title: String,
        completedPages: Int,
        totalPages: Int,
        contentText: String,
        fraction: Float
    ): ForegroundInfo {
        val notification = buildOngoingNotification(
            projectId = projectId,
            title = title,
            completedPages = completedPages,
            totalPages = totalPages,
            contentText = contentText,
            fraction = fraction
        )
        val notificationId = notificationIdFor(projectId)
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

    private fun updateProgressNotification(
        projectId: String,
        title: String,
        completedPages: Int,
        totalPages: Int,
        stageKey: String,
        contentText: String,
        fraction: Float,
        force: Boolean
    ) {
        if (!canPostNotifications()) return
        val now = SystemClock.elapsedRealtime()
        val changed = completedPages != lastNotifiedPages || stageKey != lastNotifiedStage
        if (!force && !changed && (now - lastNotificationUpdateMs) < NOTIFICATION_THROTTLE_MS) {
            return
        }
        if (!force && (now - lastNotificationUpdateMs) < 350L && stageKey == lastNotifiedStage) {
            return
        }
        lastNotificationUpdateMs = now
        lastNotifiedPages = completedPages
        lastNotifiedStage = stageKey

        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching {
            manager.notify(
                notificationIdFor(projectId),
                buildOngoingNotification(
                    projectId = projectId,
                    title = title,
                    completedPages = completedPages,
                    totalPages = totalPages,
                    contentText = contentText,
                    fraction = fraction
                )
            )
        }
    }

    private fun postCompletionNotification(
        projectId: String,
        title: String,
        text: String,
        isError: Boolean
    ) {
        if (!canPostNotifications()) return
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(
                if (isError) android.R.drawable.stat_notify_error
                else android.R.drawable.stat_sys_download_done
            )
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openProjectPendingIntent(projectId))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching {
            manager.notify(notificationIdFor(projectId) + RESULT_NOTIFICATION_OFFSET, notification)
        }
    }
}
