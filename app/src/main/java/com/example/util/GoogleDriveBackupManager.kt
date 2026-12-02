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
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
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
    const val MAX_CLOUD_BACKUPS = 5
    private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
    private const val ZIP_MIME_TYPE = "application/zip"

    private const val DRIVE_FILES_API = "https://www.googleapis.com/drive/v3/files"
    private const val DRIVE_UPLOAD_API = "https://www.googleapis.com/upload/drive/v3/files"
    private const val DRIVE_ABOUT_API = "https://www.googleapis.com/drive/v3/about"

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
     * Obtiene el correo electrónico del usuario autenticado en Google Drive.
     */
    suspend fun fetchDriveUserEmail(
        accessToken: String,
        aboutApiUrl: String = DRIVE_ABOUT_API
    ): String? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("$aboutApiUrl?fields=user(emailAddress)")
                .addHeader("Authorization", "Bearer $accessToken")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val bodyStr = response.body?.string().orEmpty()
                if (bodyStr.isBlank()) return@withContext null
                val userObj = JSONObject(bodyStr).optJSONObject("user") ?: return@withContext null
                userObj.optString("emailAddress").takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun buildTimestampedBackupFileName(now: LocalDateTime = LocalDateTime.now()): String {
        val stamp = now.format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        return "TravelCash_Backup_$stamp.zip"
    }

    /**
     * Sube una nueva copia ZIP completa de todos los viajes dentro de la carpeta
     * independiente "TravelCash" en Google Drive y mantiene un máximo de 5 copias,
     * eliminando automáticamente las más antiguas.
     */
    suspend fun uploadAllTripsBackupZip(
        accessToken: String,
        zipBytes: ByteArray,
        filesApiUrl: String = DRIVE_FILES_API,
        uploadApiUrl: String = DRIVE_UPLOAD_API,
        maxBackups: Int = MAX_CLOUD_BACKUPS
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val folderId = findOrCreateAppFolder(accessToken, filesApiUrl)
            val backupName = buildTimestampedBackupFileName()

            val metadataJson = JSONObject().apply {
                put("name", backupName)
                put("mimeType", ZIP_MIME_TYPE)
                put("parents", org.json.JSONArray().put(folderId))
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

            val request = Request.Builder()
                .url("$uploadApiUrl?uploadType=multipart")
                .addHeader("Authorization", "Bearer $accessToken")
                .post(requestBody)
                .build()

            val uploadedId = client.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("Drive upload failed (${response.code}): $bodyStr")
                    )
                }
                JSONObject(bodyStr).optString("id")
            }

            // Mantener máximo 5 copias en la carpeta TravelCash, eliminando las más antiguas
            pruneOldBackups(accessToken, folderId, maxBackups, filesApiUrl)

            Result.success(uploadedId)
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
        return listBackupFileIds(accessToken, folderId, filesApiUrl).firstOrNull()
    }

    internal fun listBackupFileIds(
        accessToken: String,
        folderId: String,
        filesApiUrl: String = DRIVE_FILES_API
    ): List<String> {
        val query = "'$folderId' in parents and trashed = false and name contains '.zip'"
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "$filesApiUrl?q=$encodedQ&spaces=drive&orderBy=modifiedTime%20desc&fields=files(id,name,modifiedTime)&pageSize=50"

        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $accessToken")
            .get()
            .build()

        client.newCall(req).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Drive file query failed (${response.code}): $bodyStr")
            }
            return parseAllFileIds(bodyStr)
        }
    }

    internal fun pruneOldBackups(
        accessToken: String,
        folderId: String,
        maxBackups: Int = MAX_CLOUD_BACKUPS,
        filesApiUrl: String = DRIVE_FILES_API
    ) {
        val allIds = listBackupFileIds(accessToken, folderId, filesApiUrl)
        if (allIds.size <= maxBackups) return
        val idsToDelete = allIds.drop(maxBackups)
        for (oldId in idsToDelete) {
            val deleteReq = Request.Builder()
                .url("$filesApiUrl/$oldId")
                .addHeader("Authorization", "Bearer $accessToken")
                .delete()
                .build()
            runCatching {
                client.newCall(deleteReq).execute().close()
            }
        }
    }

    internal fun parseAllFileIds(jsonResponse: String): List<String> {
        if (jsonResponse.isBlank()) return emptyList()
        val files = JSONObject(jsonResponse).optJSONArray("files") ?: return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until files.length()) {
            val id = files.getJSONObject(i).optString("id")
            if (id.isNotBlank()) result.add(id)
        }
        return result
    }

    internal fun parseFirstFileId(jsonResponse: String): String? {
        return parseAllFileIds(jsonResponse).firstOrNull()
    }
}

class CloudBackupNotFoundException(message: String) : Exception(message)
