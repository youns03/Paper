package com.example.data.ocr

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.local.InstalledModelEntity
import com.example.data.local.ModelDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * UI-independent coordinator for OCR model downloads, packs, pauses, resumes, retries,
 * imports, and reactive combined status (Room + WorkManager + disk verification).
 */
class ModelDownloadManager(
    context: Context,
    private val modelStorage: ModelStorageManager,
    private val modelDao: ModelDao
) {
    private val appContext = context.applicationContext
    private val workManager: WorkManager by lazy { WorkManager.getInstance(appContext) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _statuses = MutableStateFlow<List<InstalledModelStatus>>(emptyList())
    val statuses: StateFlow<List<InstalledModelStatus>> = _statuses.asStateFlow()

    private val _spaceInfo = MutableStateFlow(StorageSpaceInfo(0L, 0L, 0L))
    val spaceInfo: StateFlow<StorageSpaceInfo> = _spaceInfo.asStateFlow()

    private val refreshTick = MutableStateFlow(0L)

    init {
        scope.launch {
            _spaceInfo.value = modelStorage.getStorageSpaceInfo()
            _statuses.value = modelStorage.getAllStatuses()
            combine(
                modelDao.observeAllModels(),
                workManager.getWorkInfosByTagFlow(ModelDownloadWorker.WORK_TAG),
                refreshTick
            ) { dbList, workInfos, _ ->
                mergeStatuses(dbList, workInfos)
            }.collect { merged ->
                _statuses.value = merged
                _spaceInfo.value = modelStorage.getStorageSpaceInfo()
            }
        }
    }

    fun refresh() {
        refreshTick.value = System.currentTimeMillis()
    }

    /** Enqueues a single model plus any required paired dependencies (e.g. dict before/with rec). */
    fun enqueueModel(spec: OnDeviceModelSpec): Result<Int> {
        val chain = ModelCatalog.resolveWithDependencies(spec)
            .filter { !modelStorage.isInstalled(it) || it.version != currentInstalledVersion(it.id) }
            .filter { it.downloadUrl != null }
        if (chain.isEmpty()) return Result.success(0)

        val totalNeeded = chain.sumOf { (it.expectedSizeBytes - modelStorage.partialDownloadedBytes(it)).coerceAtLeast(0L) }
        if (!modelStorage.hasEnoughSpaceFor(totalNeeded)) {
            return Result.failure(
                IllegalStateException("لا توجد مساحة تخزين كافية لتنزيل ${spec.titleAr}.")
            )
        }

        // Order dicts before recognition models so compatibility check can use the dict immediately.
        val ordered = chain.sortedBy {
            when (it.family) {
                ModelFamily.ONNX_DICT -> 0
                ModelFamily.ONNX_DET -> 1
                else -> 2
            }
        }
        ordered.forEach { enqueueSingle(it) }
        refresh()
        return Result.success(ordered.size)
    }

    /** Smart pack download: deduplicates shared components (e.g. PP-OCRv5 Mobile Det). */
    fun enqueuePack(pack: ModelPackSpec): Result<Int> {
        val specs = pack.modelIds.mapNotNull { ModelCatalog.byId(it) }
            .filter { !modelStorage.isInstalled(it) || it.version != currentInstalledVersion(it.id) }
            .filter { it.downloadUrl != null }
        if (specs.isEmpty()) return Result.success(0)

        val totalNeeded = specs.sumOf { (it.expectedSizeBytes - modelStorage.partialDownloadedBytes(it)).coerceAtLeast(0L) }
        if (!modelStorage.hasEnoughSpaceFor(totalNeeded)) {
            return Result.failure(
                IllegalStateException("لا توجد مساحة تخزين كافية لتنزيل ${pack.titleAr}.")
            )
        }
        val ordered = specs.sortedBy {
            when (it.family) {
                ModelFamily.ONNX_DICT -> 0
                ModelFamily.ONNX_DET -> 1
                else -> 2
            }
        }
        ordered.forEach { enqueueSingle(it) }
        refresh()
        return Result.success(ordered.size)
    }

    fun pauseModel(spec: OnDeviceModelSpec) {
        workManager.cancelUniqueWork(ModelDownloadWorker.uniqueWorkName(spec.id))
        scope.launch {
            modelDao.upsert(
                InstalledModelEntity(
                    modelId = spec.id,
                    version = spec.version,
                    source = ModelInstallSource.DOWNLOADED.name,
                    installState = InstalledModelState.PAUSED.name,
                    localPath = modelStorage.fileFor(spec).absolutePath,
                    fileSizeBytes = 0L,
                    expectedBytes = spec.expectedSizeBytes,
                    downloadedBytes = modelStorage.partialDownloadedBytes(spec),
                    sha256 = null,
                    runtimeVersion = ModelCatalog.ONNX_RUNTIME_VERSION,
                    verifiedAt = 0L,
                    errorMessage = null,
                    updatedAt = System.currentTimeMillis()
                )
            )
            refresh()
        }
    }

    fun resumeModel(spec: OnDeviceModelSpec): Result<Int> {
        enqueueSingle(spec, policy = ExistingWorkPolicy.REPLACE)
        refresh()
        return Result.success(1)
    }

    fun retryModel(spec: OnDeviceModelSpec): Result<Int> = resumeModel(spec)

    private fun enqueueSingle(
        spec: OnDeviceModelSpec,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
    ) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL_ID to spec.id))
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag(ModelDownloadWorker.WORK_TAG)
            .addTag(spec.id)
            .build()
        workManager.enqueueUniqueWork(
            ModelDownloadWorker.uniqueWorkName(spec.id),
            policy,
            request
        )
    }

    private fun currentInstalledVersion(modelId: String): String? =
        _statuses.value.firstOrNull { it.spec.id == modelId && it.state == InstalledModelState.INSTALLED }?.installedVersion

    private fun mergeStatuses(
        dbList: List<InstalledModelEntity>,
        workInfos: List<WorkInfo>
    ): List<InstalledModelStatus> {
        val dbMap = dbList.associateBy { it.modelId }
        val base = modelStorage.getAllStatuses(dbMap)
        val activeWorkByModel = mutableMapOf<String, WorkInfo>()

        for (info in workInfos) {
            val tagModelId = info.tags.firstOrNull { ModelCatalog.byId(it) != null } ?: continue
            val existing = activeWorkByModel[tagModelId]
            if (existing == null || info.state == WorkInfo.State.RUNNING ||
                (existing.state.isFinished && !info.state.isFinished)
            ) {
                activeWorkByModel[tagModelId] = info
            }
        }

        return base.map { status ->
            val info = activeWorkByModel[status.spec.id] ?: return@map status
            when (info.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                    if (status.state == InstalledModelState.INSTALLED) status else status.copy(
                        state = InstalledModelState.QUEUED,
                        downloadedBytes = modelStorage.partialDownloadedBytes(status.spec),
                        errorMessage = null
                    )
                }
                WorkInfo.State.RUNNING -> {
                    val stageName = info.progress.getString(ModelDownloadWorker.KEY_STATE)
                    val stage = stageName?.let { runCatching { InstalledModelState.valueOf(it) }.getOrNull() }
                        ?: InstalledModelState.DOWNLOADING
                    val downloaded = info.progress.getLong(
                        ModelDownloadWorker.KEY_DOWNLOADED_BYTES,
                        modelStorage.partialDownloadedBytes(status.spec)
                    )
                    val prog = info.progress.getFloat(ModelDownloadWorker.KEY_PROGRESS, status.progress)
                    val speed = info.progress.getLong(ModelDownloadWorker.KEY_SPEED_BPS, 0L)
                    status.copy(
                        state = stage,
                        downloadedBytes = downloaded,
                        progress = prog,
                        speedBytesPerSec = speed,
                        errorMessage = null
                    )
                }
                WorkInfo.State.CANCELLED -> {
                    if (status.state == InstalledModelState.INSTALLED) status else {
                        val part = modelStorage.partialDownloadedBytes(status.spec)
                        if (part > 0L) {
                            status.copy(
                                state = InstalledModelState.PAUSED,
                                downloadedBytes = part,
                                progress = if (status.spec.expectedSizeBytes > 0L) {
                                    (part.toFloat() / status.spec.expectedSizeBytes).coerceIn(0f, 0.99f)
                                } else 0f
                            )
                        } else status
                    }
                }
                WorkInfo.State.FAILED -> {
                    if (status.state == InstalledModelState.INSTALLED) status else {
                        val err = info.outputData.getString(ModelDownloadWorker.KEY_ERROR) ?: status.errorMessage
                        val stateName = info.outputData.getString(ModelDownloadWorker.KEY_STATE)
                        val st = if (stateName == InstalledModelState.PAUSED.name) {
                            InstalledModelState.PAUSED
                        } else {
                            InstalledModelState.FAILED
                        }
                        status.copy(
                            state = st,
                            downloadedBytes = modelStorage.partialDownloadedBytes(status.spec),
                            errorMessage = err
                        )
                    }
                }
                WorkInfo.State.SUCCEEDED -> status
            }
        }
    }
}
