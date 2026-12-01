package com.example.util

import android.app.Activity
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Gestor de copias de seguridad en Google Drive (REST API v3).
 * Almacena y recupera el respaldo ZIP completo de todos los viajes en una
 * carpeta independiente para esta APK ("TravelCash").
 */
object GoogleDriveBackupManager {

    const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
    const val APP_FOLDER_NAME = "TravelCash"
    const val BACKUP_FILE_NAME = "TravelCash_Backup_Todos_Los_Viajes.zip"
    private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
    private const val ZIP_MIME_TYPE = "application/zip"

    private const val DRIVE_FILES_API = "https://www.googleapis.com/drive/v3/files"
    private const val DRIVE_UPLOAD_API = "https://www.googleapis.com/upload/drive/v3/files"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun buildAuthorizationRequest(): AuthorizationRequest {
        return AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
            .build()
    }

    suspend fun authorizeDrive(activity: Activity): AuthorizationResult {
        return suspendCancellableCoroutine { continuation ->
            Identity.getAuthorizationClient(activity)
                .authorize(buildAuthorizationRequest())
                .addOnSuccessListener { result ->
                    if (continuation.isActive) continuation.resume(result)
                }
                .addOnFailureListener { exc ->
                    if (continuation.isActive) continuation.resumeWithException(exc)
                }
        }
    }

    fun extractAuthorizationResultFromIntent(activity: Activity, data: Intent?): AuthorizationResult {
        return Identity.getAuthorizationClient(activity)
            .getAuthorizationResultFromIntent(data)
    }

    /**
     * Sube o actualiza el archivo ZIP completo de todos los viajes dentro de la carpeta
     * independiente "TravelCash" en Google Drive.
     */
    suspend fun uploadAllTripsBackupZip(
        accessToken: String,
        zipBytes: ByteArray,
        filesApiUrl: String = DRIVE_FILES_API,
        uploadApiUrl: String = DRIVE_UPLOAD_API
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val folderId = findOrCreateAppFolder(accessToken, filesApiUrl)
            val existingFileId = findBackupFileId(accessToken, folderId, filesApiUrl)

            val metadataJson = JSONObject().apply {
                put("name", BACKUP_FILE_NAME)
                put("mimeType", ZIP_MIME_TYPE)
                if (existingFileId == null) {
                    put("parents", org.json.JSONArray().put(folderId))
                }
            }.toString()

            val requestBody = MultipartBody.Builder()
                .setType("multipart/related".toMediaType())
                .addPart(
                    metadataJson.toRequestBody("application/json; charset=utf-8".toMediaType())
                )
                .addPart(
                    zipBytes.toRequestBody(ZIP_MIME_TYPE.toMediaType())
                )
                .build()

            val request = if (existingFileId != null) {
                Request.Builder()
                    .url("$uploadApiUrl/$existingFileId?uploadType=multipart")
                    .addHeader("Authorization", "Bearer $accessToken")
                    .patch(requestBody)
                    .build()
            } else {
                Request.Builder()
                    .url("$uploadApiUrl?uploadType=multipart")
                    .addHeader("Authorization", "Bearer $accessToken")
                    .post(requestBody)
                    .build()
            }

            client.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("Drive upload failed (${response.code}): $bodyStr")
                    )
                }
                val fileId = JSONObject(bodyStr).optString("id").ifBlank { existingFileId ?: "" }
                Result.success(fileId)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Busca la carpeta independiente "TravelCash" en Google Drive y descarga el archivo
     * ZIP de copia de seguridad completo más reciente.
     */
    suspend fun downloadAllTripsBackupZip(
        accessToken: String,
        filesApiUrl: String = DRIVE_FILES_API
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        try {
            val folderId = findAppFolderId(accessToken, filesApiUrl)
                ?: return@withContext Result.failure(CloudBackupNotFoundException("No se encontró la carpeta $APP_FOLDER_NAME en Google Drive"))

            val fileId = findBackupFileId(accessToken, folderId, filesApiUrl)
                ?: return@withContext Result.failure(CloudBackupNotFoundException("No se encontró ninguna copia de seguridad en la carpeta $APP_FOLDER_NAME"))

            val downloadReq = Request.Builder()
                .url("$filesApiUrl/$fileId?alt=media")
                .addHeader("Authorization", "Bearer $accessToken")
                .get()
                .build()

            client.newCall(downloadReq).execute().use { response ->
                if (!response.isSuccessful) {
                    val err = response.body?.string().orEmpty()
                    return@withContext Result.failure(
                        IOException("Drive download failed (${response.code}): $err")
                    )
                }
                val bytes = response.body?.bytes() ?: ByteArray(0)
                if (bytes.isEmpty()) {
                    return@withContext Result.failure(CloudBackupNotFoundException("El archivo de copia en Google Drive está vacío"))
                }
                Result.success(bytes)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun findAppFolderId(
        accessToken: String,
        filesApiUrl: String = DRIVE_FILES_API
    ): String? {
        val query = "name = '$APP_FOLDER_NAME' and mimeType = '$FOLDER_MIME_TYPE' and trashed = false"
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "$filesApiUrl?q=$encodedQ&spaces=drive&fields=files(id,name)&pageSize=5"

        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $accessToken")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Drive folder query failed (${response.code}): $bodyStr")
            }
            return parseFirstFileId(bodyStr)
        }
    }

    internal fun findOrCreateAppFolder(
        accessToken: String,
        filesApiUrl: String = DRIVE_FILES_API
    ): String {
        findAppFolderId(accessToken, filesApiUrl)?.let { return it }

        val folderJson = JSONObject().apply {
            put("name", APP_FOLDER_NAME)
            put("mimeType", FOLDER_MIME_TYPE)
        }.toString()

        val request = Request.Builder()
            .url(filesApiUrl)
            .addHeader("Authorization", "Bearer $accessToken")
            .post(folderJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Drive folder creation failed (${response.code}): $bodyStr")
            }
            return JSONObject(bodyStr).getString("id")
        }
    }

    internal fun findBackupFileId(
        accessToken: String,
        folderId: String,
        filesApiUrl: String = DRIVE_FILES_API
    ): String? {
        // 1. Buscar primero el archivo estándar exacto dentro de la carpeta TravelCash
        val exactQuery = "name = '$BACKUP_FILE_NAME' and '$folderId' in parents and trashed = false"
        val encodedExactQ = URLEncoder.encode(exactQuery, "UTF-8")
        val exactUrl = "$filesApiUrl?q=$encodedExactQ&spaces=drive&orderBy=modifiedTime%20desc&fields=files(id,name,modifiedTime)&pageSize=5"

        val exactReq = Request.Builder()
            .url(exactUrl)
            .addHeader("Authorization", "Bearer $accessToken")
            .get()
            .build()

        client.newCall(exactReq).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Drive file query failed (${response.code}): $bodyStr")
            }
            parseFirstFileId(bodyStr)?.let { return it }
        }

        // 2. Fallback: buscar cualquier archivo .zip dentro de la carpeta TravelCash
        val fallbackQuery = "'$folderId' in parents and trashed = false and name contains '.zip'"
        val encodedFallbackQ = URLEncoder.encode(fallbackQuery, "UTF-8")
        val fallbackUrl = "$filesApiUrl?q=$encodedFallbackQ&spaces=drive&orderBy=modifiedTime%20desc&fields=files(id,name,modifiedTime)&pageSize=5"

        val fallbackReq = Request.Builder()
            .url(fallbackUrl)
            .addHeader("Authorization", "Bearer $accessToken")
            .get()
            .build()

        client.newCall(fallbackReq).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Drive fallback query failed (${response.code}): $bodyStr")
            }
            return parseFirstFileId(bodyStr)
        }
    }

    internal fun parseFirstFileId(jsonResponse: String): String? {
        if (jsonResponse.isBlank()) return null
        val files = JSONObject(jsonResponse).optJSONArray("files") ?: return null
        if (files.length() == 0) return null
        return files.getJSONObject(0).optString("id").takeIf { it.isNotBlank() }
    }
}

class CloudBackupNotFoundException(message: String) : Exception(message)
