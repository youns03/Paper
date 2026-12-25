package com.example.data.remote

import com.example.core.prefs.normalizeBackendBaseUrl
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

/**
 * Retrofit contract for the Paper document backend (`backend/app/main.py`).
 *
 * Endpoints used by the Android app:
 * - `GET  /health`
 * - `POST /documents` (multipart upload, streamed by OkHttp from a file)
 * - `POST /documents/{id}/analyze?languages=ara,fra,eng`
 * - `GET  /jobs/{id}` (polling)
 * - `POST /jobs/{id}/retry`
 * - `GET  /documents/{id}/structure`
 */
interface PaperApiService {

    @GET("health")
    suspend fun health(): BackendHealth

    /** Protected probe that verifies the configured Bearer token. */
    @GET("v1/session")
    suspend fun session(): BackendSession

    /** Protected probe listing available self-hosted OCR engines and hardware mode. */
    @GET("v1/engines")
    suspend fun getEngines(): BackendEnginesStatus

    @Multipart
    @POST("v1/documents")
    suspend fun uploadDocument(
        @Part file: MultipartBody.Part,
        @Part enhancedPages: List<MultipartBody.Part> = emptyList()
    ): BackendDocument

    @POST("v1/documents/{documentId}/analysis-jobs")
    suspend fun analyzeDocument(
        @Path("documentId") documentId: String,
        @Query("languages") languages: String = "ara"
    ): BackendJob

    @GET("v1/jobs/{jobId}")
    suspend fun getJob(@Path("jobId") jobId: String): BackendJob

    @POST("v1/jobs/{jobId}/retry")
    suspend fun retryJob(
        @Path("jobId") jobId: String,
        @Query("languages") languages: String = "ara,fra,eng"
    ): BackendJob

    @POST("v1/jobs/{jobId}/pause")
    suspend fun pauseJob(@Path("jobId") jobId: String): BackendJob

    @POST("v1/jobs/{jobId}/resume")
    suspend fun resumeJob(@Path("jobId") jobId: String): BackendJob

    @GET("v1/documents/{documentId}/structure")
    suspend fun getStructure(
        @Path("documentId") documentId: String,
        @Query("schema") schema: String = "1"
    ): BackendStructure

    /** Small manifest for large PDFs; page payloads are fetched independently. */
    @GET("v1/documents/{documentId}/structure/manifest")
    suspend fun getStructureManifest(
        @Path("documentId") documentId: String,
        @Query("schema") schema: String = "1"
    ): BackendStructure

    @GET("v1/documents/{documentId}/pages/{pageIndex}")
    suspend fun getStructurePage(
        @Path("documentId") documentId: String,
        @Path("pageIndex") pageIndex: Int,
        @Query("schema") schema: String = "1"
    ): BackendPage

    @POST("v1/jobs/{jobId}/cancel")
    suspend fun cancelJob(@Path("jobId") jobId: String): BackendJob
}

/** Unchecked exception carrying a user-readable backend/local failure message. */
class BackendApiException(
    val httpCode: Int?,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

/**
 * Builds Retrofit services for a validated base URL.
 *
 * The client is intentionally small: no logging interceptor in release paths
 * (request/response bodies may contain document text), generous timeouts for
 * slow OCR uploads, and Moshi codegen adapters via [KotlinJsonAdapterFactory]
 * fallback so DTOs with defaults parse leniently.
 */
object PaperApiFactory {

    fun create(
        baseUrl: String,
        apiToken: String? = null,
        okHttpClient: OkHttpClient = defaultClient()
    ): PaperApiService {
        val normalized = normalizeBackendBaseUrl(baseUrl)
            ?: throw BackendApiException(
                httpCode = null,
                message = "عنوان الخادم غير صالح. استخدم https أو عنواناً محلياً في وضع التطوير."
            )
        val moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
        val authenticatedClient = if (apiToken.isNullOrBlank()) {
            okHttpClient
        } else {
            okHttpClient.newBuilder()
                .addInterceptor { chain ->
                    val request: Request = chain.request().newBuilder()
                        .header("Authorization", "Bearer $apiToken")
                        .build()
                    chain.proceed(request)
                }
                .build()
        }
        val retrofit = Retrofit.Builder()
            .baseUrl(normalized)
            .client(authenticatedClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
        return retrofit.create(PaperApiService::class.java)
    }

    fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .writeTimeout(600, TimeUnit.SECONDS)
        .callTimeout(900, TimeUnit.SECONDS)
        // Backend API calls must not silently follow redirects to another host
        // or downgrade an HTTPS request to cleartext HTTP.
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(true)
        .build()
}

/** Extracts a human-readable message from a FastAPI error response body. */
fun parseBackendErrorBody(body: String?): String? {
    if (body.isNullOrBlank()) return null
    val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    val parsed = runCatching { moshi.adapter(BackendError::class.java).fromJson(body) }.getOrNull()
    return parsed?.detail?.takeIf { it.isNotBlank() }
}
