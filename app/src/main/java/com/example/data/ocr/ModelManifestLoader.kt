package com.example.data.ocr

import android.content.Context
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.io.File
import java.net.URI

data class LoadedModelManifest(
    val schemaVersion: Int,
    val manifestVersion: String,
    val trustedHosts: Set<String>,
    val models: List<OnDeviceModelSpec>
)

@JsonClass(generateAdapter = true)
internal data class RawManifestDto(
    val schemaVersion: Int = 1,
    val manifestVersion: String = "1.0.0",
    val minAppRuntimeVersion: String? = null,
    val maxAppRuntimeVersion: String? = null,
    val trustedHosts: List<String> = emptyList(),
    val models: List<RawModelDto> = emptyList()
)

@JsonClass(generateAdapter = true)
internal data class RawModelDto(
    val id: String = "",
    val name: String? = null,
    val titleAr: String? = null,
    val descriptionAr: String? = null,
    val version: String = "1.0.0",
    val family: String = "",
    val format: String = "",
    val downloadUrl: String? = null,
    val configUrl: String? = null,
    val fileSizeBytes: Long = 0L,
    val minExpectedBytes: Long? = null,
    val sha256: String? = null,
    val relativePath: String = "",
    val supportedLanguages: List<String> = emptyList(),
    val requiredDictId: String? = null,
    val requiredRuntimeVersion: String = "1.16.0",
    val inputShape: List<Int> = emptyList(),
    val outputShape: List<Int> = emptyList(),
    val preprocessing: RawPreprocessingDto? = null,
    val postprocessing: RawPostprocessingDto? = null,
    val dependencies: List<String> = emptyList(),
    val license: String = "Apache-2.0",
    val sourceRepo: String? = null,
    val optional: Boolean = false
)

@JsonClass(generateAdapter = true)
internal data class RawPreprocessingDto(
    val imgMode: String = "BGR",
    val resizeLong: Int? = null,
    val targetHeight: Int? = null,
    val maxWidth: Int? = null,
    val mean: List<Float> = listOf(0.5f, 0.5f, 0.5f),
    val std: List<Float> = listOf(0.5f, 0.5f, 0.5f),
    val scale: Float = 1f / 255f
)

@JsonClass(generateAdapter = true)
internal data class RawPostprocessingDto(
    val type: String = "",
    val thresh: Float = 0.30f,
    val boxThresh: Float = 0.60f,
    val maxCandidates: Int = 1000,
    val unclipRatio: Float = 1.5f,
    val reverseArabic: Boolean = false,
    val expectedDictLines: Int? = null
)

/**
 * Loads and validates the central OCR model manifest (`assets/model_manifest.json` or an updated
 * cached manifest in `filesDir/models/manifests/`).
 *
 * Uses Moshi codegen (zero reflection, JVM-testable, R8-safe) and enforces HTTPS-only URLs,
 * trusted host allowlist, path confinement, and ONNX Runtime semver compatibility.
 */
object ModelManifestLoader {

    private const val ASSET_FILE = "model_manifest.json"
    private const val CACHED_FILE = "model_manifest.json"

    private val moshi: Moshi by lazy { Moshi.Builder().build() }
    private val adapter by lazy { moshi.adapter(RawManifestDto::class.java) }

    val defaultTrustedHosts: Set<String> = setOf(
        "huggingface.co",
        "hf.co",
        "raw.githubusercontent.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    fun isUrlTrusted(url: String?, trustedHosts: Set<String> = defaultTrustedHosts): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase() ?: return false
        return trustedHosts.any { allowed ->
            val a = allowed.lowercase()
            host == a || host.endsWith(".$a")
        }
    }

    fun isRuntimeCompatible(
        requiredVersion: String,
        currentVersion: String = ModelCatalog.ONNX_RUNTIME_VERSION
    ): Boolean {
        val req = parseSemver(requiredVersion) ?: return false
        val cur = parseSemver(currentVersion) ?: return false
        return compareSemver(cur, req) >= 0
    }

    fun loadFromAssetsAndCache(context: Context, manifestsDir: File): LoadedModelManifest {
        val assetJson = runCatching {
            context.assets.open(ASSET_FILE).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull()
        val cachedFile = File(manifestsDir, CACHED_FILE)
        val cachedJson = cachedFile.takeIf { it.isFile }?.runCatching { readText(Charsets.UTF_8) }?.getOrNull()

        val assetManifest = assetJson?.let { runCatching { parseManifestJson(it) }.getOrNull() }
        val cachedManifest = cachedJson?.let { runCatching { parseManifestJson(it) }.getOrNull() }

        val chosen = when {
            cachedManifest != null && assetManifest != null &&
                cachedManifest.manifestVersion > assetManifest.manifestVersion -> cachedManifest
            assetManifest != null -> assetManifest
            cachedManifest != null -> cachedManifest
            else -> LoadedModelManifest(1, "fallback", defaultTrustedHosts, ModelCatalog.defaultModels)
        }
        ModelCatalog.updateFromManifest(chosen.models)
        return chosen
    }

    /**
     * Parses and strictly validates a manifest JSON payload.
     * Drops any model entry that uses a non-HTTPS/untrusted URL, traversal path, or incompatible runtime.
     */
    fun parseManifestJson(jsonText: String): LoadedModelManifest {
        val root = adapter.fromJson(jsonText) ?: throw IllegalArgumentException("Empty manifest JSON")
        val hostsFromJson = root.trustedHosts.map { it.trim().lowercase() }.filter { it.isNotBlank() }.toSet()
        val effectiveHosts = if (hostsFromJson.isEmpty()) defaultTrustedHosts else hostsFromJson

        val parsed = mutableListOf<OnDeviceModelSpec>()
        for (item in root.models) {
            val id = item.id.trim()
            if (id.isBlank()) continue
            val family = runCatching { ModelFamily.valueOf(item.family) }.getOrNull() ?: continue
            val downloadUrl = item.downloadUrl?.takeIf { it.isNotBlank() }
            if (downloadUrl != null && !isUrlTrusted(downloadUrl, effectiveHosts)) continue
            if (!isRuntimeCompatible(item.requiredRuntimeVersion)) continue
            val relPath = item.relativePath.trim()
            if (relPath.isBlank() || relPath.contains("..") || relPath.startsWith("/")) continue
            val ext = item.format.lowercase()
            if (ext !in setOf("onnx", "txt", "traineddata", "yml")) continue

            val sizeBytes = item.fileSizeBytes.coerceAtLeast(0L)
            val pre = item.preprocessing?.let {
                ModelPreprocessingConfig(
                    imgMode = it.imgMode,
                    resizeLong = it.resizeLong,
                    targetHeight = it.targetHeight,
                    maxWidth = it.maxWidth,
                    mean = it.mean.ifEmpty { listOf(0.5f, 0.5f, 0.5f) },
                    std = it.std.ifEmpty { listOf(0.5f, 0.5f, 0.5f) },
                    scale = it.scale
                )
            } ?: ModelPreprocessingConfig()

            val post = item.postprocessing?.let {
                ModelPostprocessingConfig(
                    type = it.type,
                    thresh = it.thresh,
                    boxThresh = it.boxThresh,
                    maxCandidates = it.maxCandidates,
                    unclipRatio = it.unclipRatio,
                    reverseArabic = it.reverseArabic,
                    expectedDictLines = it.expectedDictLines
                )
            } ?: ModelPostprocessingConfig()

            val langs = item.supportedLanguages.filter { it.isNotBlank() }
            parsed += OnDeviceModelSpec(
                id = id,
                family = family,
                name = item.name?.takeIf { it.isNotBlank() } ?: id,
                titleAr = item.titleAr?.takeIf { it.isNotBlank() } ?: id,
                descriptionAr = item.descriptionAr.orEmpty(),
                version = item.version,
                languageCode = langs.firstOrNull()?.takeUnless { it == "mul" },
                supportedLanguages = langs,
                relativePath = relPath,
                approxSizeMb = if (sizeBytes > 0L) (sizeBytes / (1024f * 1024f)) else 0f,
                expectedSizeBytes = sizeBytes,
                minExpectedBytes = item.minExpectedBytes ?: (sizeBytes * 0.95).toLong().coerceAtLeast(100L),
                downloadUrl = downloadUrl,
                configUrl = item.configUrl?.takeIf { isUrlTrusted(it, effectiveHosts) },
                expectedSha256 = item.sha256?.takeIf { it.length == 64 }?.lowercase(),
                fileExtension = ext,
                requiredDictId = item.requiredDictId?.takeIf { it.isNotBlank() },
                requiredRuntimeVersion = item.requiredRuntimeVersion,
                inputShape = item.inputShape,
                outputShape = item.outputShape,
                preprocessing = pre,
                postprocessing = post,
                dependencies = item.dependencies.filter { it.isNotBlank() },
                license = item.license,
                sourceRepo = item.sourceRepo?.takeIf { it.isNotBlank() },
                optional = item.optional
            )
        }

        return LoadedModelManifest(
            schemaVersion = root.schemaVersion,
            manifestVersion = root.manifestVersion,
            trustedHosts = effectiveHosts,
            models = parsed
        )
    }

    private fun parseSemver(v: String): Triple<Int, Int, Int>? {
        val parts = v.trim().split(".")
        if (parts.isEmpty()) return null
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
        return Triple(major, minor, patch)
    }

    private fun compareSemver(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>): Int {
        if (a.first != b.first) return a.first.compareTo(b.first)
        if (a.second != b.second) return a.second.compareTo(b.second)
        return a.third.compareTo(b.third)
    }
}
