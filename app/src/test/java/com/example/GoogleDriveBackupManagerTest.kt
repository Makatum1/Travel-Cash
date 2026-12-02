package com.example

import com.example.data.model.ParticipantEntity
import com.example.data.model.TripEntity
import com.example.domain.BackupReminderHelper
import com.example.util.CloudBackupNotFoundException
import com.example.util.ExportImportManager
import com.example.util.GoogleDriveBackupManager
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GoogleDriveBackupManagerTest {

    @Test
    fun `uploadAllTripsBackupZip creates TravelCash folder and uploads ZIP then downloadAllTripsBackupZip restores it`() = runBlocking {
        val trip = TripEntity(
            id = "t-cloud-1",
            title = "Camino Cloud",
            startDate = "2026-08-01",
            endDate = "2026-08-10",
            budget = 500.0,
            baseCurrency = "EUR"
        )
        val participant = ParticipantEntity(
            id = "p-cloud-1",
            tripId = trip.id,
            name = "Lucía",
            avatarColor = "#0066FF"
        )
        val baos = ByteArrayOutputStream()
        ExportImportManager.writeTripsToZip(
            outputStream = baos,
            tripsToExport = listOf(trip),
            allParticipants = listOf(participant),
            allExpenses = emptyList(),
            allIncomes = emptyList()
        )
        val expectedZipBytes = baos.toByteArray()

        var folderCreated = false
        var uploadedBytes = ByteArray(0)
        var uploadMethod = ""

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/drive/v3/files") { exchange ->
            val method = exchange.requestMethod
            val path = exchange.requestURI.path
            val query = exchange.requestURI.rawQuery.orEmpty()

            if (method == "GET" && path == "/drive/v3/files/file-123" && query.contains("alt=media")) {
                exchange.sendResponseHeaders(200, uploadedBytes.size.toLong())
                exchange.responseBody.use { it.write(uploadedBytes) }
                return@createContext
            }

            if (method == "GET") {
                val json = if (query.contains("mimeType")) {
                    if (folderCreated) {
                        """{"files":[{"id":"folder-999","name":"TravelCash"}]}"""
                    } else {
                        """{"files":[]}"""
                    }
                } else {
                    if (uploadedBytes.isNotEmpty()) {
                        """{"files":[{"id":"file-123","name":"TravelCash_Backup_Todos_Los_Viajes.zip"}]}"""
                    } else {
                        """{"files":[]}"""
                    }
                }
                val bytes = json.toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
                return@createContext
            }

            if (method == "POST" && path == "/drive/v3/files") {
                folderCreated = true
                val json = """{"id":"folder-999","name":"TravelCash"}""".toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(200, json.size.toLong())
                exchange.responseBody.use { it.write(json) }
                return@createContext
            }

            exchange.sendResponseHeaders(404, -1)
        }

        server.createContext("/upload/drive/v3/files") { exchange ->
            uploadMethod = exchange.requestMethod
            val rawBody = exchange.requestBody.readBytes()
            // Extract ZIP payload from multipart body (starts with PK\u0003\u0004)
            val pkIndex = rawBody.indices.firstOrNull { idx ->
                idx + 3 < rawBody.size &&
                    rawBody[idx] == 0x50.toByte() &&
                    rawBody[idx + 1] == 0x4B.toByte() &&
                    rawBody[idx + 2] == 0x03.toByte() &&
                    rawBody[idx + 3] == 0x04.toByte()
            } ?: 0
            // Strip trailing \r\n--boundary--\r\n
            uploadedBytes = rawBody.copyOfRange(pkIndex, pkIndex + expectedZipBytes.size)
            val json = """{"id":"file-123","name":"TravelCash_Backup_Todos_Los_Viajes.zip"}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, json.size.toLong())
            exchange.responseBody.use { it.write(json) }
        }

        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val uploadResult = GoogleDriveBackupManager.uploadAllTripsBackupZip(
                accessToken = "fake-token",
                zipBytes = expectedZipBytes,
                filesApiUrl = "$baseUrl/drive/v3/files",
                uploadApiUrl = "$baseUrl/upload/drive/v3/files"
            )
            assertTrue(uploadResult.isSuccess)
            assertEquals("file-123", uploadResult.getOrNull())
            assertTrue(folderCreated)
            assertEquals("POST", uploadMethod)

            val downloadResult = GoogleDriveBackupManager.downloadAllTripsBackupZip(
                accessToken = "fake-token",
                filesApiUrl = "$baseUrl/drive/v3/files"
            )
            assertTrue(downloadResult.isSuccess)
            val downloadedBytes = downloadResult.getOrThrow()
            assertArrayEquals(expectedZipBytes, downloadedBytes)

            val imported = ExportImportManager.readTripsFromBytes(downloadedBytes)
            assertEquals(1, imported.size)
            assertEquals("Camino Cloud", imported[0].trip.title)
            assertEquals("Lucía", imported[0].participants.first().name)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `downloadAllTripsBackupZip returns CloudBackupNotFoundException when TravelCash folder does not exist`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/drive/v3/files") { exchange ->
            val bytes = """{"files":[]}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val result = GoogleDriveBackupManager.downloadAllTripsBackupZip(
                accessToken = "fake-token",
                filesApiUrl = "$baseUrl/drive/v3/files"
            )
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is CloudBackupNotFoundException)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `uploadAllTripsBackupZip keeps at most 5 backups and deletes oldest`() = runBlocking {
        val deletedIds = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/drive/v3/files") { exchange ->
            val method = exchange.requestMethod
            val path = exchange.requestURI.path
            val query = exchange.requestURI.rawQuery.orEmpty()

            if (method == "DELETE") {
                val id = path.substringAfterLast("/")
                deletedIds.add(id)
                exchange.sendResponseHeaders(204, -1)
                return@createContext
            }

            if (method == "GET") {
                val json = if (query.contains("mimeType")) {
                    """{"files":[{"id":"folder-999","name":"TravelCash"}]}"""
                } else {
                    // 7 files ordered newest -> oldest
                    """{"files":[
                        {"id":"f7","name":"TravelCash_Backup_7.zip"},
                        {"id":"f6","name":"TravelCash_Backup_6.zip"},
                        {"id":"f5","name":"TravelCash_Backup_5.zip"},
                        {"id":"f4","name":"TravelCash_Backup_4.zip"},
                        {"id":"f3","name":"TravelCash_Backup_3.zip"},
                        {"id":"f2","name":"TravelCash_Backup_2.zip"},
                        {"id":"f1","name":"TravelCash_Backup_1.zip"}
                    ]}"""
                }
                val bytes = json.toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
                return@createContext
            }
            exchange.sendResponseHeaders(404, -1)
        }

        server.createContext("/upload/drive/v3/files") { exchange ->
            exchange.requestBody.readBytes()
            val json = """{"id":"f7","name":"TravelCash_Backup_7.zip"}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, json.size.toLong())
            exchange.responseBody.use { it.write(json) }
        }

        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val result = GoogleDriveBackupManager.uploadAllTripsBackupZip(
                accessToken = "fake-token",
                zipBytes = byteArrayOf(1, 2, 3),
                filesApiUrl = "$baseUrl/drive/v3/files",
                uploadApiUrl = "$baseUrl/upload/drive/v3/files",
                maxBackups = 5
            )
            assertTrue(result.isSuccess)
            assertEquals(listOf("f2", "f1"), deletedIds)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `BackupReminderHelper triggers after 7 days and respects 24h snooze`() {
        val dayMs = BackupReminderHelper.ONE_DAY_MS
        val t0 = 1_000_000_000L

        // 6 days later -> not overdue
        assertFalse(BackupReminderHelper.isBackupOverdue(t0, 0L, t0 + 6 * dayMs, hasTrips = true))

        // 7 days later -> overdue
        assertTrue(BackupReminderHelper.isBackupOverdue(t0, 0L, t0 + 7 * dayMs, hasTrips = true))
        assertEquals(7, BackupReminderHelper.daysSinceLastBackup(t0, t0 + 7 * dayMs))

        // No trips -> never overdue
        assertFalse(BackupReminderHelper.isBackupOverdue(t0, 0L, t0 + 10 * dayMs, hasTrips = false))

        // Snoozed 2 hours ago -> still suppressed
        val reminderShownAt = t0 + 7 * dayMs
        assertFalse(BackupReminderHelper.isBackupOverdue(t0, reminderShownAt, reminderShownAt + 2 * 60 * 60 * 1000L, hasTrips = true))

        // 24h after snooze -> reminds again
        assertTrue(BackupReminderHelper.isBackupOverdue(t0, reminderShownAt, reminderShownAt + dayMs, hasTrips = true))
    }

    @Test
    fun `fetchDriveUserEmail extracts emailAddress from Drive about endpoint`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/drive/v3/about") { exchange ->
            val bytes = """{"user":{"displayName":"Viajero","emailAddress":"viajero@gmail.com"}}""".toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val email = GoogleDriveBackupManager.fetchDriveUserEmail(
                accessToken = "fake-token",
                aboutApiUrl = "$baseUrl/drive/v3/about"
            )
            assertEquals("viajero@gmail.com", email)
        } finally {
            server.stop(0)
        }
    }
}
