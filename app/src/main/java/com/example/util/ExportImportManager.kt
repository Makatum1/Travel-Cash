package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import com.example.data.model.AvatarColorPalette
import com.example.data.model.CategoryCatalog
import com.example.data.model.ExpenseEntity
import com.example.data.model.ExpenseSplit
import com.example.data.model.IncomeContribution
import com.example.data.model.IncomeEntity
import com.example.data.model.ParticipantEntity
import com.example.data.model.TripEntity
import com.example.domain.DebtCalculator
import com.example.ui.theme.AppLanguage
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.roundToLong

data class CsvColumnMapping(
    val dateColIndex: Int = -1,
    val amountColIndex: Int = -1,
    val currencyColIndex: Int = -1,
    val categoryColIndex: Int = -1,
    val placeColIndex: Int = -1,
    val notesColIndex: Int = -1,
    val paidByColIndex: Int = -1,
    val paymentMethodColIndex: Int = -1,
    val countryColIndex: Int = -1,
    val latColIndex: Int = -1,
    val lonColIndex: Int = -1
)

data class ParsedCsvSheet(
    val headers: List<String>,
    val rows: List<List<String>>,
    val suggestedMapping: CsvColumnMapping,
    val isStandardAutoDetected: Boolean
)

data class CsvRejectedRow(
    val rowNumber: Int,
    val rawPreview: String,
    val reason: String
)

data class CsvConversionResult(
    val newParticipants: List<ParticipantEntity>,
    val newExpenses: List<ExpenseEntity>,
    val rejectedRows: List<CsvRejectedRow>
)

data class BackupPayload(
    val trips: List<TripEntity>,
    val participants: List<ParticipantEntity>,
    val expenses: List<ExpenseEntity>,
    val incomes: List<IncomeEntity>,
    val activeTripId: String? = null,
    val themeMode: String? = null,
    val language: String? = null
)

data class TripPackage(
    val trip: TripEntity,
    val participants: List<ParticipantEntity>,
    val expenses: List<ExpenseEntity>,
    val incomes: List<IncomeEntity>
)

object ExportImportManager {

    private fun round2(v: Double): Double = (v * 100.0).roundToLong() / 100.0

    /**
     * Normaliza el nombre de un viaje eliminando tildes/acentos, espacios sobrantes
     * y convirtiendo a minúsculas para comparar duplicados estrictamente sin importar
     * mayúsculas, minúsculas ni acentos (ej. "Paris", "paris" y "París" resultan en "paris").
     */
    fun normalizeTripName(name: String): String {
        return Normalizer.normalize(name, Normalizer.Form.NFD)
            .replace("\\p{InCombiningDiacriticalMarks}+".toRegex(), "")
            .trim()
            .lowercase(Locale.ROOT)
    }

    /**
     * Asegura que la primera letra del nombre del viaje se guarde siempre en mayúscula.
     */
    fun capitalizeTripName(name: String): String {
        val trimmed = name.trim()
        return trimmed.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString()
        }
    }

    private const val ZIP_MEDIA_PREFIX = "zip_media://"
    private const val MAX_MEDIA_ENTRY_BYTES: Long = 20L * 1024 * 1024 // 20 MB por foto/tique

    /**
     * Exporta uno o varios viajes dentro de un archivo .zip.
     * Si se proporciona [context], empaqueta también las fotos y tiques accesibles dentro de media/.
     */
    fun writeTripsToZip(
        outputStream: OutputStream,
        tripsToExport: List<TripEntity>,
        allParticipants: List<ParticipantEntity>,
        allExpenses: List<ExpenseEntity>,
        allIncomes: List<IncomeEntity>,
        context: Context? = null
    ) {
        if (tripsToExport.isEmpty()) return
        val baos = ByteArrayOutputStream()
        val usedNames = mutableSetOf<String>()
        val bundledUriToZipPath = mutableMapOf<String, String>()
        var mediaCounter = 1

        fun bundleMediaUriIfPossible(uriStr: String?, zipOut: ZipOutputStream): String? {
            if (uriStr.isNullOrBlank()) return uriStr
            if (context == null) return uriStr
            bundledUriToZipPath[uriStr]?.let { return "$ZIP_MEDIA_PREFIX$it" }

            val mediaBytes = runCatching {
                openAttachmentInputStream(context, uriStr)?.use { input ->
                    val imgBaos = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0L
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        total += read
                        if (total > MAX_MEDIA_ENTRY_BYTES) return@use null
                        imgBaos.write(buf, 0, read)
                    }
                    imgBaos.toByteArray()
                }
            }.getOrNull() ?: return uriStr

            if (mediaBytes.isEmpty()) return uriStr

            val ext = guessMediaExtension(context, uriStr)
            val entryPath = "media/img_${mediaCounter++}.$ext"
            runCatching {
                zipOut.putNextEntry(ZipEntry(entryPath))
                zipOut.write(mediaBytes)
                zipOut.closeEntry()
                bundledUriToZipPath[uriStr] = entryPath
            }.onFailure {
                return uriStr
            }
            return "$ZIP_MEDIA_PREFIX$entryPath"
        }

        ZipOutputStream(baos).use { zipOut ->
            tripsToExport.forEach { trip ->
                val mappedTrip = trip.copy(
                    headerPhotoUri = bundleMediaUriIfPossible(trip.headerPhotoUri, zipOut)
                )
                val parts = allParticipants
                    .filter { it.tripId == trip.id }
                    .map { p -> p.copy(photoUri = bundleMediaUriIfPossible(p.photoUri, zipOut)) }
                val exps = allExpenses
                    .filter { it.tripId == trip.id }
                    .map { e ->
                        val mappedPhotos = e.photos.mapNotNull { photoUri ->
                            bundleMediaUriIfPossible(photoUri, zipOut)
                        }
                        e.copy(photos = mappedPhotos)
                    }
                val incs = allIncomes.filter { it.tripId == trip.id }
                val jsonContent = exportFullBackupJson(
                    trips = listOf(mappedTrip),
                    participants = parts,
                    expenses = exps,
                    incomes = incs
                )
                val baseName = trip.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "viaje" }
                var candidate = "$baseName.json"
                var suffix = 2
                while (!usedNames.add(candidate.lowercase(Locale.ROOT))) {
                    candidate = "${baseName}_$suffix.json"
                    suffix++
                }
                val zipEntry = ZipEntry(candidate)
                zipOut.putNextEntry(zipEntry)
                zipOut.write(jsonContent.toByteArray(Charsets.UTF_8))
                zipOut.closeEntry()
            }
        }
        outputStream.write(baos.toByteArray())
        outputStream.flush()
    }

    private fun guessMediaExtension(context: Context, uriStr: String): String {
        val uri = Uri.parse(uriStr)
        val mime = if (uri.scheme == "content") context.contentResolver.getType(uri) else null
        val fromMime = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        if (!fromMime.isNullOrBlank()) return fromMime.lowercase(Locale.ROOT)
        val rawPath = uri.path ?: uriStr
        val ext = rawPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (ext in setOf("jpg", "jpeg", "png", "webp")) ext else "jpg"
    }

    private const val MAX_IMPORT_FILE_BYTES: Long = 100L * 1024 * 1024 // 100 MB
    private const val MAX_ZIP_ENTRIES: Int = 5000
    private const val MAX_ZIP_ENTRY_UNCOMPRESSED_BYTES: Long = 50L * 1024 * 1024 // 50 MB por archivo
    private const val MAX_ZIP_TOTAL_UNCOMPRESSED_BYTES: Long = 250L * 1024 * 1024 // 250 MB total

    /**
     * Lee un archivo .zip o .json desde un InputStream respetando el límite máximo de tamaño
     * y extrae todos los paquetes de viajes (incluyendo fotos/tiques si se pasa [context]).
     */
    fun readTripsFromZip(inputStream: InputStream, context: Context? = null): List<TripPackage> {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var totalRead = 0L
        var n: Int
        while (inputStream.read(buffer).also { n = it } != -1) {
            totalRead += n
            if (totalRead > MAX_IMPORT_FILE_BYTES) {
                throw SecurityException("El archivo supera el límite máximo permitido de importación.")
            }
            baos.write(buffer, 0, n)
        }
        return readTripsFromBytes(baos.toByteArray(), context)
    }

    /**
     * Detecta automáticamente si los bytes corresponden a un archivo .zip (con uno o varios .json y media/)
     * o a un archivo .json individual exportado directamente desde un viaje, y extrae todos los viajes válidos.
     * Incluye protección frente a Zip Bomb, exceso de entradas y Zip Slip.
     */
    fun readTripsFromBytes(bytes: ByteArray, context: Context? = null): List<TripPackage> {
        if (bytes.isEmpty()) return emptyList()
        if (bytes.size.toLong() > MAX_IMPORT_FILE_BYTES) {
            throw SecurityException("El archivo supera el límite máximo permitido de importación.")
        }
        val results = mutableListOf<TripPackage>()
        val isZipHeader = bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

        if (isZipHeader) {
            val jsonEntries = mutableListOf<String>()
            val restoredMediaMap = mutableMapOf<String, String>()
            val mediaDir = context?.let { File(it.filesDir, "imported_media").apply { mkdirs() } }

            ZipInputStream(ByteArrayInputStream(bytes)).use { zipIn ->
                val buffer = ByteArray(8192)
                var entry = zipIn.nextEntry
                var entryCount = 0
                var totalUncompressedBytes = 0L

                while (entry != null) {
                    entryCount++
                    if (entryCount > MAX_ZIP_ENTRIES) {
                        throw SecurityException("El archivo ZIP supera el número máximo de archivos permitido ($MAX_ZIP_ENTRIES).")
                    }
                    val entryName = entry.name
                    val isUnsafePath = entryName.contains("..") ||
                        entryName.startsWith("/") ||
                        entryName.startsWith("\\")
                    if (isUnsafePath) {
                        throw SecurityException("Ruta no válida dentro del archivo ZIP.")
                    }

                    if (!entry.isDirectory && !entryName.startsWith("__MACOSX/", ignoreCase = true)) {
                        val entryBaos = ByteArrayOutputStream()
                        var entryBytes = 0L
                        var read: Int
                        while (zipIn.read(buffer).also { read = it } != -1) {
                            entryBytes += read
                            totalUncompressedBytes += read
                            if (entryBytes > MAX_ZIP_ENTRY_UNCOMPRESSED_BYTES ||
                                totalUncompressedBytes > MAX_ZIP_TOTAL_UNCOMPRESSED_BYTES
                            ) {
                                throw SecurityException("El contenido descomprimido del ZIP supera el límite permitido.")
                            }
                            entryBaos.write(buffer, 0, read)
                        }

                        if (entryName.startsWith("media/", ignoreCase = true)) {
                            if (mediaDir != null && entryBytes <= MAX_MEDIA_ENTRY_BYTES) {
                                val cleanFileName = entryName.substringAfterLast('/')
                                    .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                                    .ifBlank { "img.jpg" }
                                val destFile = File(mediaDir, "${UUID.randomUUID().toString().take(8)}_$cleanFileName")
                                runCatching {
                                    destFile.writeBytes(entryBaos.toByteArray())
                                    restoredMediaMap["$ZIP_MEDIA_PREFIX$entryName"] = Uri.fromFile(destFile).toString()
                                }
                            }
                        } else {
                            val rawText = entryBaos.toString(Charsets.UTF_8.name())
                                .trimStart('\uFEFF')
                                .trim()
                            val looksLikeJson = entryName.endsWith(".json", ignoreCase = true) ||
                                entryName.endsWith(".txt", ignoreCase = true) ||
                                rawText.startsWith("{") ||
                                rawText.startsWith("[")
                            if (looksLikeJson && rawText.isNotEmpty()) {
                                jsonEntries.add(rawText)
                            }
                        }
                    }
                    zipIn.closeEntry()
                    entry = zipIn.nextEntry
                }
            }

            jsonEntries.forEach { rawJson ->
                runCatching {
                    val pkgs = extractPackagesFromJson(rawJson)
                    pkgs.forEach { pkg ->
                        results.add(remapPackageMedia(pkg, restoredMediaMap))
                    }
                }
            }
        }

        if (results.isEmpty() && !isZipHeader) {
            val rawText = String(bytes, Charsets.UTF_8)
                .trimStart('\uFEFF')
                .trim()
            if (rawText.startsWith("{") || rawText.startsWith("[")) {
                results.addAll(extractPackagesFromJson(rawText))
            }
        }

        return results
    }

    private fun remapPackageMedia(
        pkg: TripPackage,
        restoredMediaMap: Map<String, String>
    ): TripPackage {
        if (restoredMediaMap.isEmpty()) return pkg
        fun mapUri(uri: String?): String? {
            if (uri.isNullOrBlank()) return uri
            return restoredMediaMap[uri] ?: if (uri.startsWith(ZIP_MEDIA_PREFIX)) null else uri
        }
        return TripPackage(
            trip = pkg.trip.copy(headerPhotoUri = mapUri(pkg.trip.headerPhotoUri)),
            participants = pkg.participants.map { it.copy(photoUri = mapUri(it.photoUri)) },
            expenses = pkg.expenses.map { e ->
                e.copy(photos = e.photos.mapNotNull { mapUri(it) })
            },
            incomes = pkg.incomes
        )
    }

    private fun extractPackagesFromJson(rawJson: String): List<TripPackage> {
        val extracted = mutableListOf<TripPackage>()
        val trimmed = rawJson.trimStart('\uFEFF').trim()
        if (trimmed.isEmpty()) return emptyList()

        // Soporte para raíz JSONArray (lista directa de viajes o paquetes)
        if (trimmed.startsWith("[")) {
            runCatching {
                val arr = JSONArray(trimmed)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { obj ->
                        extracted.addAll(extractPackagesFromJson(obj.toString()))
                    }
                }
            }
            return extracted
        }

        runCatching {
            val payload = parseFullBackupJson(trimmed)
            if (payload.trips.size == 1) {
                val trip = payload.trips.first()
                val parts = payload.participants.filter { it.tripId == trip.id || it.tripId.isBlank() }
                    .map { if (it.tripId.isBlank()) it.copy(tripId = trip.id) else it }
                val exps = payload.expenses.filter { it.tripId == trip.id || it.tripId.isBlank() }
                    .map { if (it.tripId.isBlank()) it.copy(tripId = trip.id) else it }
                val incs = payload.incomes.filter { it.tripId == trip.id || it.tripId.isBlank() }
                    .map { if (it.tripId.isBlank()) it.copy(tripId = trip.id) else it }
                extracted.add(TripPackage(trip, parts, exps, incs))
            } else {
                payload.trips.forEach { trip ->
                    val parts = payload.participants.filter { it.tripId == trip.id }
                    val exps = payload.expenses.filter { it.tripId == trip.id }
                    val incs = payload.incomes.filter { it.tripId == trip.id }
                    extracted.add(TripPackage(trip, parts, exps, incs))
                }
            }
        }
        return extracted
    }

    // =========================================================================
    // 1. EXPORTACIÓN CSV (Viaje individual y Listado general de viajes)
    // =========================================================================
    fun generateTripExpensesCsv(
        trip: TripEntity,
        participants: List<ParticipantEntity>,
        expenses: List<ExpenseEntity>
    ): String {
        val partMap = participants.associateBy { it.id }
        val sb = StringBuilder()
        sb.appendLine("Fecha,Lugar,Categoria,Notas,Importe,Moneda,ImporteMonedaBase,MonedaBase,TipoCambio,PagadoPor,MetodoPago,Pais,Latitud,Longitud,DiasProrrateo")
        expenses.sortedBy { it.date }.forEach { exp ->
            val payerName = if (exp.paidById == DebtCalculator.BOTE_COMUN_ID) {
                "Bote Común"
            } else {
                partMap[exp.paidById]?.name ?: "Viajero"
            }
            val row = listOf(
                escapeCsv(exp.date),
                escapeCsv(exp.placeName),
                escapeCsv(exp.category),
                escapeCsv(exp.notes),
                String.format(Locale.US, "%.2f", exp.amount),
                escapeCsv(exp.currency),
                String.format(Locale.US, "%.2f", exp.amountInBaseCurrency),
                escapeCsv(trip.baseCurrency),
                String.format(Locale.US, "%.4f", exp.exchangeRate),
                escapeCsv(payerName),
                escapeCsv(exp.paymentMethod),
                escapeCsv(exp.country),
                exp.latitude?.toString() ?: "",
                exp.longitude?.toString() ?: "",
                exp.prorationDays?.toString() ?: ""
            )
            sb.appendLine(row.joinToString(","))
        }
        return sb.toString()
    }

    fun generateAllTripsSummaryCsv(
        trips: List<TripEntity>,
        participants: List<ParticipantEntity>,
        expenses: List<ExpenseEntity>,
        incomes: List<IncomeEntity>
    ): String {
        val sb = StringBuilder()
        sb.appendLine("TituloViaje,FechaInicio,FechaFin,MonedaBase,Presupuesto,TotalGastado,TotalIngresosBote,SaldoExtra,NumParticipantes,NumGastos")
        trips.forEach { trip ->
            val tParts = participants.filter { it.tripId == trip.id }
            val tExps = expenses.filter { it.tripId == trip.id }
            val tIncs = incomes.filter { it.tripId == trip.id }
            val spent = tExps.sumOf { it.amountInBaseCurrency }
            val inc = tIncs.sumOf { it.amount }
            val extra = if (trip.budget != null && trip.budget > 0) {
                trip.budget - spent + inc
            } else {
                inc - spent
            }
            val row = listOf(
                escapeCsv(trip.title),
                escapeCsv(trip.startDate),
                escapeCsv(trip.endDate),
                escapeCsv(trip.baseCurrency),
                trip.budget?.let { String.format(Locale.US, "%.2f", it) } ?: "Sin limite",
                String.format(Locale.US, "%.2f", spent),
                String.format(Locale.US, "%.2f", inc),
                String.format(Locale.US, "%.2f", extra),
                tParts.size.toString(),
                tExps.size.toString()
            )
            sb.appendLine(row.joinToString(","))
        }
        return sb.toString()
    }

    private fun escapeCsv(value: String): String {
        val normalized = value.replace("\r", " ").replace("\n", " ")
        val trimmedStart = normalized.trimStart()
        val neutralized = if (
            trimmedStart.startsWith("=") ||
            trimmedStart.startsWith("+") ||
            trimmedStart.startsWith("-") ||
            trimmedStart.startsWith("@") ||
            normalized.startsWith("\t")
        ) {
            "'$normalized"
        } else {
            normalized
        }
        return if (neutralized.contains(",") || neutralized.contains("\"") || neutralized.contains(";")) {
            "\"${neutralized.replace("\"", "\"\"")}\""
        } else {
            neutralized
        }
    }

    // =========================================================================
    // 2. IMPORTACIÓN INTELIGENTE DE CSV (TravelSpend + Mapeo Manual)
    // =========================================================================
    fun parseCsvContent(rawCsv: String): ParsedCsvSheet {
        val lines = rawCsv.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) {
            return ParsedCsvSheet(emptyList(), emptyList(), CsvColumnMapping(), false)
        }

        val firstLine = lines.first()
        val delimiter = if (firstLine.count { it == ';' } > firstLine.count { it == ',' }) ';' else ','

        val parsedLines = lines.map { splitCsvLine(it, delimiter) }
        val headers = parsedLines.first()
        val dataRows = parsedLines.drop(1).filter { row -> row.any { it.isNotBlank() } }

        var dateIdx = -1
        var amountIdx = -1
        var currencyIdx = -1
        var categoryIdx = -1
        var placeIdx = -1
        var notesIdx = -1
        var paidByIdx = -1
        var methodIdx = -1
        var countryIdx = -1
        var latIdx = -1
        var lonIdx = -1

        headers.forEachIndexed { idx, h ->
            val norm = h.lowercase(Locale.ROOT).trim()
            when {
                dateIdx == -1 && (norm.contains("date") || norm.contains("fecha") || norm == "dia" || norm == "día") -> dateIdx = idx
                amountIdx == -1 && (norm == "amount" || norm == "importe" || norm == "valor" || norm == "total" || norm == "gasto" || norm == "price" || norm == "cost") -> amountIdx = idx
                currencyIdx == -1 && (norm.contains("curr") || norm == "moneda" || norm == "divisa" || norm == "iso") -> currencyIdx = idx
                categoryIdx == -1 && (norm.contains("cat") || norm == "tipo" || norm == "type") -> categoryIdx = idx
                placeIdx == -1 && (norm.contains("place") || norm.contains("lugar") || norm.contains("estab") || norm.contains("merchant") || norm.contains("title") || norm.contains("concepto") || norm.contains("comercio")) -> placeIdx = idx
                notesIdx == -1 && (norm.contains("note") || norm.contains("nota") || norm.contains("desc") || norm.contains("coment")) -> notesIdx = idx
                paidByIdx == -1 && (norm.contains("paid") || norm.contains("pagad") || norm.contains("pagó") || norm.contains("pago por") || norm.contains("payer") || norm.contains("quien") || norm.contains("autor")) -> paidByIdx = idx
                methodIdx == -1 && (norm.contains("method") || norm.contains("metodo") || norm.contains("método") || norm.contains("forma")) -> methodIdx = idx
                countryIdx == -1 && (norm.contains("country") || norm.contains("pais") || norm.contains("país")) -> countryIdx = idx
                latIdx == -1 && (norm == "lat" || norm.contains("latitud") || norm.contains("latitude")) -> latIdx = idx
                lonIdx == -1 && (norm == "lon" || norm == "lng" || norm.contains("longitud") || norm.contains("longitude")) -> lonIdx = idx
            }
        }

        // Reconoce automáticamente si tiene al menos Fecha + Importe y alguna columna descriptiva (Categoría o Lugar o Pagador)
        val isAutoRecognized = dateIdx >= 0 && amountIdx >= 0 && (categoryIdx >= 0 || placeIdx >= 0 || notesIdx >= 0)

        val mapping = CsvColumnMapping(
            dateColIndex = dateIdx,
            amountColIndex = amountIdx,
            currencyColIndex = currencyIdx,
            categoryColIndex = categoryIdx,
            placeColIndex = placeIdx,
            notesColIndex = notesIdx,
            paidByColIndex = paidByIdx,
            paymentMethodColIndex = methodIdx,
            countryColIndex = countryIdx,
            latColIndex = latIdx,
            lonColIndex = lonIdx
        )

        return ParsedCsvSheet(
            headers = headers,
            rows = dataRows,
            suggestedMapping = mapping,
            isStandardAutoDetected = isAutoRecognized
        )
    }

    private fun splitCsvLine(line: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == delimiter && !inQuotes -> {
                    result.add(current.toString().trim())
                    current.clear()
                }
                else -> current.append(ch)
            }
            i++
        }
        result.add(current.toString().trim())
        return result
    }

    fun convertRowsToEntities(
        tripId: String,
        baseCurrency: String,
        existingParticipants: List<ParticipantEntity>,
        rows: List<List<String>>,
        mapping: CsvColumnMapping
    ): Pair<List<ParticipantEntity>, List<ExpenseEntity>> {
        val detailed = convertRowsToEntitiesDetailed(tripId, baseCurrency, existingParticipants, rows, mapping)
        return detailed.newParticipants to detailed.newExpenses
    }

    fun convertRowsToEntitiesDetailed(
        tripId: String,
        baseCurrency: String,
        existingParticipants: List<ParticipantEntity>,
        rows: List<List<String>>,
        mapping: CsvColumnMapping
    ): CsvConversionResult {
        val allParticipants = existingParticipants.toMutableList()
        val createdParticipants = mutableListOf<ParticipantEntity>()
        val createdExpenses = mutableListOf<ExpenseEntity>()
        val rejectedRows = mutableListOf<CsvRejectedRow>()

        fun getOrCreateParticipant(rawName: String): String {
            val clean = rawName.trim().ifEmpty { "Viajero 1" }
            if (clean.equals("Bote Común", ignoreCase = true) || clean.equals("Bote", ignoreCase = true)) {
                return DebtCalculator.BOTE_COMUN_ID
            }
            val found = allParticipants.find { it.name.equals(clean, ignoreCase = true) }
            if (found != null) return found.id
            val color = AvatarColorPalette.colors[allParticipants.size % AvatarColorPalette.colors.size]
            val newPart = ParticipantEntity(
                id = "part-${UUID.randomUUID().toString().take(8)}",
                tripId = tripId,
                name = clean,
                avatarColor = color
            )
            allParticipants.add(newPart)
            createdParticipants.add(newPart)
            return newPart.id
        }

        // Paso 1: Leer TODOS los participantes del CSV antes de repartir gastos
        if (mapping.paidByColIndex >= 0) {
            rows.forEach { row ->
                val rawPayer = if (mapping.paidByColIndex in row.indices) row[mapping.paidByColIndex].trim() else ""
                if (rawPayer.isNotBlank()) {
                    getOrCreateParticipant(rawPayer)
                }
            }
        }

        if (allParticipants.isEmpty()) {
            getOrCreateParticipant("Viajero principal")
        }

        val finalPartIds = allParticipants.map { it.id }
        val finalCount = finalPartIds.size.coerceAtLeast(1)

        // Paso 2: Validar cada fila (importe, fecha y tipo de cambio) y registrar filas rechazadas
        rows.forEachIndexed { index, row ->
            fun col(idx: Int): String = if (idx in row.indices) row[idx].trim() else ""
            val rowNum = index + 2 // +1 por cabecera, +1 por base 1
            val preview = row.take(4).joinToString(" | ").take(60)

            val rawAmountStr = col(mapping.amountColIndex)
                .replace("€", "")
                .replace("$", "")
                .replace(" ", "")
                .let { s ->
                    if (s.contains(",") && s.contains(".")) {
                        if (s.lastIndexOf(',') > s.lastIndexOf('.')) {
                            s.replace(".", "").replace(",", ".")
                        } else {
                            s.replace(",", "")
                        }
                    } else {
                        s.replace(",", ".")
                    }
                }

            val amount = rawAmountStr.toDoubleOrNull()
            if (amount == null || amount.isNaN() || amount.isInfinite() || amount <= 0.0) {
                rejectedRows.add(
                    CsvRejectedRow(
                        rowNumber = rowNum,
                        rawPreview = preview,
                        reason = "Importe inválido (${col(mapping.amountColIndex).ifBlank { "vacío" }})"
                    )
                )
                return@forEachIndexed
            }

            val rawDate = col(mapping.dateColIndex)
            val dateIso = if (mapping.dateColIndex >= 0) {
                val parsedDate = FormatUtils.parseFlexibleDateToIsoOrNull(rawDate)
                if (parsedDate == null) {
                    rejectedRows.add(
                        CsvRejectedRow(
                            rowNumber = rowNum,
                            rawPreview = preview,
                            reason = "Fecha inválida (${rawDate.ifBlank { "vacía" }})"
                        )
                    )
                    return@forEachIndexed
                }
                parsedDate
            } else {
                LocalDate.now().toString()
            }

            val rawCurr = col(mapping.currencyColIndex).uppercase(Locale.ROOT)
            val currency = if (mapping.currencyColIndex >= 0 && rawCurr.isNotBlank()) {
                if (rawCurr.length != 3) {
                    rejectedRows.add(
                        CsvRejectedRow(
                            rowNumber = rowNum,
                            rawPreview = preview,
                            reason = "Moneda inválida ($rawCurr)"
                        )
                    )
                    return@forEachIndexed
                }
                rawCurr
            } else {
                baseCurrency
            }

            val rate = CurrencyCatalog.getExchangeRateOrNull(currency, baseCurrency)
            if (rate == null) {
                rejectedRows.add(
                    CsvRejectedRow(
                        rowNumber = rowNum,
                        rawPreview = preview,
                        reason = "Sin tipo de cambio para $currency → $baseCurrency"
                    )
                )
                return@forEachIndexed
            }
            val amountBase = round2(amount * rate)

            val rawCat = col(mapping.categoryColIndex)
            val matchedCat = CategoryCatalog.categories.find {
                it.name.equals(rawCat, ignoreCase = true) ||
                        (rawCat.isNotBlank() && it.name.lowercase(Locale.ROOT).contains(rawCat.lowercase(Locale.ROOT)))
            }?.name ?: "General (Personalizable)"

            val place = col(mapping.placeColIndex).ifEmpty {
                col(mapping.notesColIndex).take(35).ifEmpty { matchedCat }
            }
            val notes = col(mapping.notesColIndex)
            val country = col(mapping.countryColIndex)
            val method = col(mapping.paymentMethodColIndex).ifEmpty { "Tarjeta" }
            val payerName = col(mapping.paidByColIndex)
            val paidById = if (payerName.isNotBlank()) {
                getOrCreateParticipant(payerName)
            } else {
                allParticipants.first().id
            }

            val lat = col(mapping.latColIndex).replace(",", ".").toDoubleOrNull()
            val lon = col(mapping.lonColIndex).replace(",", ".").toDoubleOrNull()

            val expId = "exp-csv-${System.currentTimeMillis()}-$index"
            val perPerson = round2(amountBase / finalCount)
            val pct = round2(100.0 / finalCount)
            val splits = finalPartIds.mapIndexed { sIdx, pid ->
                val splitAmt = if (sIdx == finalCount - 1) round2(amountBase - perPerson * (finalCount - 1)) else perPerson
                ExpenseSplit(
                    id = "$expId-s-$sIdx",
                    expenseId = expId,
                    participantId = pid,
                    amount = splitAmt,
                    percentage = pct
                )
            }

            createdExpenses.add(
                ExpenseEntity(
                    id = expId,
                    tripId = tripId,
                    amount = round2(amount),
                    currency = currency,
                    amountInBaseCurrency = amountBase,
                    exchangeRate = rate,
                    category = matchedCat,
                    date = dateIso,
                    paymentMethod = method,
                    notes = notes,
                    latitude = lat,
                    longitude = lon,
                    placeName = place,
                    country = country,
                    paidById = paidById,
                    photos = emptyList(),
                    splits = splits,
                    prorationDays = null,
                    createdAt = System.currentTimeMillis() + index
                )
            )
        }

        return CsvConversionResult(
            newParticipants = createdParticipants,
            newExpenses = createdExpenses,
            rejectedRows = rejectedRows
        )
    }

    // =========================================================================
    // 3. GENERACIÓN DE REPORTE PDF PROFESIONAL MULTIPÁGINA
    // =========================================================================
    fun writeTripPdfReport(
        outputStream: OutputStream,
        trip: TripEntity,
        participants: List<ParticipantEntity>,
        expenses: List<ExpenseEntity>,
        incomes: List<IncomeEntity>,
        context: Context? = null,
        language: AppLanguage = AppLanguage.ES,
        dayFilterIso: String? = null
    ) {
        val pdfDocument = PdfDocument()
        val pageWidth = 595 // A4 standard points
        val pageHeight = 842
        val margin = 32f

        val texts = PdfTexts.get(language)
        val locale = language.locale

        val debtResult = DebtCalculator.calculateDebtBalances(participants, expenses, incomes)
        val totalSpent = expenses
            .filter { !CategoryCatalog.isDebtSettlementExpense(it) }
            .sumOf { it.amountInBaseCurrency }
        val totalIncome = incomes.sumOf { it.amount }
        val commonPotBalance = debtResult.availableBote
        val totalPendingDebts = round2(
            debtResult.participantBalances.sumOf { kotlin.math.max(0.0, -it.netBalance) }
        )
        val extraBalance = round2(commonPotBalance - totalPendingDebts)
        val timePattern = when (locale.language.lowercase(Locale.ROOT)) {
            "zh" -> "yyyy/MM/dd HH:mm"
            "de", "pl" -> "dd.MM.yyyy HH:mm"
            "nl" -> "dd-MM-yyyy HH:mm"
            else -> "dd/MM/yyyy HH:mm"
        }
        val genTime = LocalDateTime.now().format(DateTimeFormatter.ofPattern(timePattern, locale))

        var pageNumber = 1
        var currentPage = pdfDocument.startPage(
            PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
        )
        var canvas: Canvas = currentPage.canvas
        var y = margin

        // Pinceles tipográficos
        val headerTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 17.5f
            color = Color.WHITE
        }
        val headerBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 8.5f
            color = Color.parseColor("#7DD3FC")
        }
        val headerSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textSize = 9.5f
            color = Color.parseColor("#E0F2FE")
        }
        val headerMetaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textSize = 8.5f
            color = Color.parseColor("#BAE6FD")
        }
        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 12.5f
            color = Color.parseColor("#0F172A")
        }
        val cardLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 8f
        }
        val cardValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 12f
        }
        val bodyBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 9f
            color = Color.parseColor("#1E293B")
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textSize = 8.5f
            color = Color.parseColor("#334155")
        }
        val bodySubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textSize = 8f
            color = Color.parseColor("#64748B")
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textSize = 8f
            color = Color.parseColor("#94A3B8")
            textAlign = Paint.Align.CENTER
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        val sectionSpacing = 28f // 2 líneas en blanco de separación entre cada apartado

        fun drawFooter() {
            val maxFooterTitleWidth = pageWidth - margin * 2 - 100f
            val baseTitle = if (trip.title.isNotBlank()) trip.title.trim() else texts.defaultTripTitle
            var titleText = if (!dayFilterIso.isNullOrBlank()) {
                "$baseTitle (${FormatUtils.formatShortDate(dayFilterIso, locale)})"
            } else {
                baseTitle
            }
            var footerStr = String.format(locale, texts.pageFooterPattern, pageNumber, titleText)
            if (footerPaint.measureText(footerStr) > maxFooterTitleWidth) {
                while (titleText.length > 3 && footerPaint.measureText(String.format(locale, texts.pageFooterPattern, pageNumber, "$titleText...")) > maxFooterTitleWidth) {
                    titleText = titleText.dropLast(1)
                }
                titleText = "$titleText..."
                footerStr = String.format(locale, texts.pageFooterPattern, pageNumber, titleText)
            }
            canvas.drawText(footerStr, pageWidth / 2f, pageHeight - 16f, footerPaint)
        }

        fun ensureSpace(requiredHeight: Float) {
            if (y + requiredHeight > pageHeight - margin - 22f) {
                drawFooter()
                pdfDocument.finishPage(currentPage)
                pageNumber++
                currentPage = pdfDocument.startPage(
                    PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                )
                canvas = currentPage.canvas
                y = margin
            }
        }

        // =====================================================================
        // ENCABEZADO EJECUTIVO CON ICONO/FOTO DEL VIAJE
        // =====================================================================
        val headerH = 88f
        // Fondo armónico elegante con el resto de la app (Deep Ocean Petrol / Navy #033E5C)
        fillPaint.color = Color.parseColor("#033E5C")
        val headerRect = RectF(margin, y, pageWidth - margin, y + headerH)
        canvas.drawRoundRect(headerRect, 14f, 14f, fillPaint)

        // Borde fino decorativo para acabado prémium
        strokePaint.color = Color.parseColor("#0E5E8A")
        strokePaint.strokeWidth = 1f
        canvas.drawRoundRect(headerRect, 14f, 14f, strokePaint)

        // Icono o foto del viaje: si no se cambia utiliza por defecto el de portada adaptado a esas medidas
        val iconSize = 58f
        val iconX = margin + 14f
        val iconY = y + 15f
        var tripIconRendered = false

        val tripBitmap = if (!trip.headerPhotoUri.isNullOrBlank()) {
            decodeScaledBitmap(context, trip.headerPhotoUri, 140, 140)
        } else {
            // Portada por defecto de Travel Cash
            decodeResourceScaledBitmap(context, com.example.R.drawable.app_splash_screen, 160, 160)
        } ?: run {
            decodeResourceScaledBitmap(context, com.example.R.drawable.app_splash_screen, 160, 160)
        }

        if (tripBitmap != null) {
            try {
                val iconRect = RectF(iconX, iconY, iconX + iconSize, iconY + iconSize)
                val bw = tripBitmap.width
                val bh = tripBitmap.height
                // Adaptado a las medidas exactas del cuadro manteniendo proporción (center-crop)
                val srcRect = if (bw > 0 && bh > 0) {
                    if (bw > bh) {
                        val offset = (bw - bh) / 2
                        Rect(offset, 0, offset + bh, bh)
                    } else if (bh > bw) {
                        val offset = (bh - bw) / 2
                        Rect(0, offset, bw, offset + bw)
                    } else {
                        Rect(0, 0, bw, bh)
                    }
                } else null

                canvas.save()
                val clipPath = android.graphics.Path().apply {
                    addRoundRect(iconRect, 10f, 10f, android.graphics.Path.Direction.CW)
                }
                canvas.clipPath(clipPath)
                canvas.drawBitmap(tripBitmap, srcRect, iconRect, null)
                canvas.restore()

                strokePaint.color = Color.parseColor("#38BDF8")
                strokePaint.strokeWidth = 1.5f
                canvas.drawRoundRect(iconRect, 10f, 10f, strokePaint)
                tripIconRendered = true
            } catch (_: Throwable) {
            } finally {
                tripBitmap.recycle()
            }
        }

        if (!tripIconRendered) {
            // Icono distintivo de Travel Cash con pin de viaje (fallback vectorial sin recursos)
            val iconRect = RectF(iconX, iconY, iconX + iconSize, iconY + iconSize)
            fillPaint.color = Color.parseColor("#0284C7")
            canvas.drawRoundRect(iconRect, 10f, 10f, fillPaint)

            fillPaint.color = Color.parseColor("#38BDF8")
            canvas.drawCircle(iconX + iconSize / 2f, iconY + 23f, 11f, fillPaint)

            fillPaint.color = Color.WHITE
            val pinPath = android.graphics.Path().apply {
                moveTo(iconX + iconSize / 2f, iconY + 45f)
                lineTo(iconX + iconSize / 2f - 11f, iconY + 25f)
                lineTo(iconX + iconSize / 2f + 11f, iconY + 25f)
                close()
            }
            canvas.drawPath(pinPath, fillPaint)

            fillPaint.color = Color.parseColor("#0284C7")
            canvas.drawCircle(iconX + iconSize / 2f, iconY + 23f, 4.5f, fillPaint)

            strokePaint.color = Color.parseColor("#7DD3FC")
            strokePaint.strokeWidth = 1.2f
            canvas.drawRoundRect(iconRect, 10f, 10f, strokePaint)
        }

        // Textos del encabezado
        val textLeft = iconX + iconSize + 14f
        val headerBadgeText = if (!dayFilterIso.isNullOrBlank()) {
            val dateLabel = FormatUtils.formatShortDate(dayFilterIso, locale)
            val dailyPrefix = when (language) {
                AppLanguage.ES -> "REPORTE DIARIO"
                AppLanguage.EN -> "DAILY REPORT"
                AppLanguage.FR -> "RAPPORT QUOTIDIEN"
                AppLanguage.DE -> "TAGESBERICHT"
                AppLanguage.IT -> "RAPPORTO GIORNALIERO"
                AppLanguage.PT -> "RELATÓRIO DIÁRIO"
                AppLanguage.NL -> "DAGELIJKS RAPPORT"
                AppLanguage.PL -> "RAPORT DZIENNY"
                AppLanguage.ZH -> "每日报告"
            }
            "$dailyPrefix • $dateLabel"
        } else {
            texts.headerBadge
        }
        canvas.drawText(headerBadgeText, textLeft, y + 23f, headerBadgePaint)
        canvas.drawText(trip.title.take(36), textLeft, y + 44f, headerTitlePaint)
        val headerDatesSubtitle = if (!dayFilterIso.isNullOrBlank()) {
            "${FormatUtils.formatLongDate(dayFilterIso, locale)}   •   ${texts.baseCurrencyLabel} ${trip.baseCurrency}"
        } else {
            "${texts.datesLabel} ${FormatUtils.formatShortDate(trip.startDate, locale)} - ${FormatUtils.formatShortDate(trip.endDate, locale)}   •   ${texts.baseCurrencyLabel} ${trip.baseCurrency}"
        }
        canvas.drawText(headerDatesSubtitle, textLeft, y + 61f, headerSubPaint)
        canvas.drawText(
            "${texts.generatedLabel} $genTime   •   ${texts.travelersLabel} ${participants.size}   •   ${texts.recordedExpensesLabel} ${expenses.size}",
            textLeft,
            y + 76f,
            headerMetaPaint
        )
        // Dos líneas en blanco desde el título a donde empieza 1. Resumen Financiero
        y += headerH + sectionSpacing

        // =====================================================================
        // 1. RESUMEN FINANCIERO Y ESTADÍSTICAS (TARJETAS ESTILIZADAS CON COLORES)
        // =====================================================================
        canvas.drawText(texts.section1Title, margin, y, sectionPaint)
        y += 14f
        val boxW = (pageWidth - margin * 2 - 16f) / 3f

        data class MetricCard(
            val label: String,
            val value: String,
            val bgHex: String,
            val borderHex: String,
            val labelColorHex: String,
            val valueColorHex: String
        )

        val row1Cards = listOf(
            MetricCard(texts.totalBudget, trip.budget?.let { FormatUtils.formatCurrency(it, trip.baseCurrency, locale) } ?: texts.noLimit, "#F0F9FF", "#BAE6FD", "#0369A1", "#0C4A6E"),
            MetricCard(texts.totalSpent, FormatUtils.formatCurrency(totalSpent, trip.baseCurrency, locale), "#F8FAFC", "#CBD5E1", "#475569", "#0F172A"),
            if (extraBalance >= 0) {
                MetricCard(texts.extraBalance, FormatUtils.formatSignedCurrency(extraBalance, trip.baseCurrency, locale), "#ECFDF5", "#6EE7B7", "#047857", "#065F46")
            } else {
                MetricCard(texts.budgetOverrun, FormatUtils.formatSignedCurrency(extraBalance, trip.baseCurrency, locale), "#FEF2F2", "#FCA5A5", "#B91C1C", "#991B1B")
            }
        )

        row1Cards.forEachIndexed { idx, card ->
            val left = margin + idx * (boxW + 8f)
            val rect = RectF(left, y, left + boxW, y + 46f)
            fillPaint.color = Color.parseColor(card.bgHex)
            canvas.drawRoundRect(rect, 7f, 7f, fillPaint)
            strokePaint.color = Color.parseColor(card.borderHex)
            strokePaint.strokeWidth = 1f
            canvas.drawRoundRect(rect, 7f, 7f, strokePaint)

            cardLabelPaint.color = Color.parseColor(card.labelColorHex)
            canvas.drawText(card.label, left + 10f, y + 16f, cardLabelPaint)

            cardValuePaint.color = Color.parseColor(card.valueColorHex)
            canvas.drawText(card.value, left + 10f, y + 36f, cardValuePaint)
        }
        y += 52f

        val row2Cards = listOf(
            MetricCard(texts.potContributions, "+${FormatUtils.formatCurrency(totalIncome, trip.baseCurrency, locale)}", "#F0FDF4", "#86EFAC", "#15803D", "#14532D"),
            MetricCard(texts.spentFromPot, FormatUtils.formatCurrency(debtResult.totalSpentFromBoteDirectly, trip.baseCurrency, locale), "#FFFBEB", "#FDE68A", "#B45309", "#78350F"),
            if (commonPotBalance >= 0) {
                MetricCard(texts.currentPotBalance, FormatUtils.formatSignedCurrency(commonPotBalance, trip.baseCurrency, locale), "#ECFDF5", "#6EE7B7", "#047857", "#065F46")
            } else {
                MetricCard(texts.potDeficit, FormatUtils.formatSignedCurrency(commonPotBalance, trip.baseCurrency, locale), "#FEF2F2", "#FCA5A5", "#B91C1C", "#991B1B")
            }
        )

        row2Cards.forEachIndexed { idx, card ->
            val left = margin + idx * (boxW + 8f)
            val rect = RectF(left, y, left + boxW, y + 46f)
            fillPaint.color = Color.parseColor(card.bgHex)
            canvas.drawRoundRect(rect, 7f, 7f, fillPaint)
            strokePaint.color = Color.parseColor(card.borderHex)
            strokePaint.strokeWidth = 1f
            canvas.drawRoundRect(rect, 7f, 7f, strokePaint)

            cardLabelPaint.color = Color.parseColor(card.labelColorHex)
            canvas.drawText(card.label, left + 10f, y + 16f, cardLabelPaint)

            cardValuePaint.color = Color.parseColor(card.valueColorHex)
            canvas.drawText(card.value, left + 10f, y + 36f, cardValuePaint)
        }
        y += 46f + sectionSpacing

        // =====================================================================
        // 2. DESGLOSE POR CATEGORÍA CON GRÁFICA VISUAL DE PORCENTAJES
        // =====================================================================
        ensureSpace(70f)
        canvas.drawText(texts.section2Title, margin, y, sectionPaint)
        y += 14f

        val catStats = expenses.groupBy { CategoryCatalog.resolveCategoryName(it) }
            .map { (cat, list) ->
                val sum = list.sumOf { it.amountInBaseCurrency }
                val count = list.size
                val pct = if (totalSpent > 0) (sum / totalSpent) * 100.0 else 0.0
                Triple(cat, count, Pair(sum, pct))
            }
            .sortedByDescending { it.third.first }

        if (catStats.isEmpty()) {
            canvas.drawText(texts.noCategories, margin + 10f, y + 12f, bodyPaint)
            y += 20f
        } else {
            fillPaint.color = Color.parseColor("#F1F5F9")
            canvas.drawRoundRect(RectF(margin, y, pageWidth - margin, y + 19f), 4f, 4f, fillPaint)
            strokePaint.color = Color.parseColor("#E2E8F0")
            strokePaint.strokeWidth = 0.8f
            canvas.drawRoundRect(RectF(margin, y, pageWidth - margin, y + 19f), 4f, 4f, strokePaint)

            canvas.drawText(texts.colCategory, margin + 12f, y + 13f, bodyBoldPaint)
            canvas.drawText(texts.colExpenseCount, margin + 180f, y + 13f, bodyBoldPaint)
            canvas.drawText(texts.colTotalAmount, margin + 270f, y + 13f, bodyBoldPaint)
            canvas.drawText(texts.colVisualShare, margin + 380f, y + 13f, bodyBoldPaint)
            y += 22f

            catStats.forEach { (cat, count, sumAndPct) ->
                ensureSpace(19f)
                val (sum, pct) = sumAndPct
                val catInfo = CategoryCatalog.getCategory(cat)

                // Círculo de color de categoría
                fillPaint.color = Color.parseColor(catInfo.hexColor)
                canvas.drawCircle(margin + 16f, y + 8.5f, 4f, fillPaint)

                val displayCatName = CategoryCatalog.displayName(cat, language)
                val countLabel = if (CategoryCatalog.isDebtSettlementCategory(cat)) {
                    when (language) {
                        AppLanguage.ES -> if (count == 1) "1 pago" else "$count pagos"
                        AppLanguage.EN -> if (count == 1) "1 payment" else "$count payments"
                        AppLanguage.FR -> if (count == 1) "1 paiement" else "$count paiements"
                        AppLanguage.IT -> if (count == 1) "1 pagamento" else "$count pagamenti"
                        AppLanguage.ZH -> "$count 笔付款"
                        AppLanguage.NL -> if (count == 1) "1 betaling" else "$count betalingen"
                        AppLanguage.DE -> if (count == 1) "1 Zahlung" else "$count Zahlungen"
                        AppLanguage.PL -> if (count == 1) "1 płatność" else "$count płatności"
                        AppLanguage.PT -> if (count == 1) "1 pagamento" else "$count pagamentos"
                    }
                } else {
                    "$count ${texts.expensesUnit}"
                }
                canvas.drawText(displayCatName.take(24), margin + 26f, y + 12f, bodyBoldPaint)
                canvas.drawText(countLabel, margin + 180f, y + 12f, bodyPaint)
                canvas.drawText(FormatUtils.formatCurrency(sum, trip.baseCurrency, locale), margin + 270f, y + 12f, bodyBoldPaint)
                canvas.drawText(String.format(locale, "%.1f%%", pct), margin + 380f, y + 12f, bodyBoldPaint)

                // Barra visual de porcentaje proporcional
                val maxBarW = 75f
                val barW = (maxBarW * (pct.toFloat() / 100f)).coerceIn(1.5f, maxBarW)
                fillPaint.color = Color.parseColor("#E2E8F0")
                canvas.drawRoundRect(RectF(margin + 425f, y + 4f, margin + 425f + maxBarW, y + 12f), 3f, 3f, fillPaint)
                fillPaint.color = Color.parseColor(catInfo.hexColor)
                canvas.drawRoundRect(RectF(margin + 425f, y + 4f, margin + 425f + barW, y + 12f), 3f, 3f, fillPaint)

                y += 18f
            }
        }
        y += sectionSpacing

        // =====================================================================
        // 3. LIQUIDACIÓN DE CUENTAS (TRANSFERENCIAS PENDIENTES)
        // =====================================================================
        ensureSpace(70f)
        canvas.drawText(texts.section3Title, margin, y, sectionPaint)
        y += 14f

        if (debtResult.transactions.isEmpty()) {
            val okRect = RectF(margin, y, pageWidth - margin, y + 28f)
            fillPaint.color = Color.parseColor("#ECFDF5")
            canvas.drawRoundRect(okRect, 6f, 6f, fillPaint)
            strokePaint.color = Color.parseColor("#6EE7B7")
            strokePaint.strokeWidth = 1f
            canvas.drawRoundRect(okRect, 6f, 6f, strokePaint)

            val okPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#047857")
                textSize = 9.5f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText(texts.accountsSettledOk, margin + 14f, y + 18f, okPaint)
            y += 28f
        } else {
            debtResult.transactions.forEach { tx ->
                ensureSpace(28f)
                val txRect = RectF(margin, y, pageWidth - margin, y + 26f)
                fillPaint.color = Color.parseColor("#F8FAFC")
                canvas.drawRoundRect(txRect, 6f, 6f, fillPaint)
                strokePaint.color = Color.parseColor("#E2E8F0")
                strokePaint.strokeWidth = 1f
                canvas.drawRoundRect(txRect, 6f, 6f, strokePaint)

                // Texto quién paga a quién
                canvas.drawText(tx.fromName, margin + 12f, y + 17f, bodyBoldPaint)
                val fromW = bodyBoldPaint.measureText(tx.fromName)
                canvas.drawText(texts.mustTransferTo, margin + 12f + fromW, y + 17f, bodySubPaint)
                val arrowW = bodySubPaint.measureText(texts.mustTransferTo)

                val receiverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textSize = 9f
                    color = Color.parseColor("#047857")
                }
                canvas.drawText(tx.toName, margin + 12f + fromW + arrowW, y + 17f, receiverPaint)

                // Píldora de importe destacada
                val pillW = 90f
                val pillRect = RectF(pageWidth - margin - pillW - 8f, y + 4f, pageWidth - margin - 8f, y + 22f)
                fillPaint.color = Color.parseColor("#EFF6FF")
                canvas.drawRoundRect(pillRect, 4f, 4f, fillPaint)
                strokePaint.color = Color.parseColor("#BFDBFE")
                strokePaint.strokeWidth = 1f
                canvas.drawRoundRect(pillRect, 4f, 4f, strokePaint)

                val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#1E40AF")
                    textSize = 9.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                }
                canvas.drawText(FormatUtils.formatCurrency(tx.amount, trip.baseCurrency, locale), pillRect.centerX(), y + 16.5f, pillPaint)

                y += 32f
            }
        }
        y += sectionSpacing

        // =====================================================================
        // 4. BALANCE DETALLADO POR PARTICIPANTE
        // =====================================================================
        ensureSpace(80f)
        canvas.drawText(texts.section4Title, margin, y, sectionPaint)
        y += 14f

        fillPaint.color = Color.parseColor("#F1F5F9")
        canvas.drawRoundRect(RectF(margin, y, pageWidth - margin, y + 20f), 4f, 4f, fillPaint)
        strokePaint.color = Color.parseColor("#E2E8F0")
        strokePaint.strokeWidth = 0.8f
        canvas.drawRoundRect(RectF(margin, y, pageWidth - margin, y + 20f), 4f, 4f, strokePaint)

        canvas.drawText(texts.colParticipant, margin + 10f, y + 14f, bodyBoldPaint)
        canvas.drawText(texts.colPaidPocket, margin + 130f, y + 14f, bodyBoldPaint)
        canvas.drawText(texts.colContributedPot, margin + 220f, y + 14f, bodyBoldPaint)
        canvas.drawText(texts.colOwedShare, margin + 315f, y + 14f, bodyBoldPaint)
        canvas.drawText(texts.colFinalNet, margin + 420f, y + 14f, bodyBoldPaint)
        y += 24f

        debtResult.participantBalances.forEachIndexed { idx, b ->
            ensureSpace(20f)
            if (idx % 2 == 1) {
                fillPaint.color = Color.parseColor("#F8FAFC")
                canvas.drawRect(margin, y, pageWidth - margin, y + 18f, fillPaint)
            }
            canvas.drawText(b.participantName, margin + 10f, y + 13f, bodyBoldPaint)
            canvas.drawText(FormatUtils.formatCurrency(b.totalExpensesPaid, trip.baseCurrency, locale), margin + 130f, y + 13f, bodyPaint)
            canvas.drawText(FormatUtils.formatCurrency(b.totalBoteContributed, trip.baseCurrency, locale), margin + 220f, y + 13f, bodyPaint)
            canvas.drawText(FormatUtils.formatCurrency(b.totalExpensesOwed, trip.baseCurrency, locale), margin + 315f, y + 13f, bodyPaint)

            // Balance neto con color semántico según resultado
            val netColorHex = when {
                b.netBalance > 0.005 -> "#047857"
                b.netBalance < -0.005 -> "#B91C1C"
                else -> "#64748B"
            }
            val netPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textSize = 9.5f
                color = Color.parseColor(netColorHex)
            }
            canvas.drawText(FormatUtils.formatSignedCurrency(b.netBalance, trip.baseCurrency, locale), margin + 420f, y + 13f, netPaint)
            y += 19f
        }

        // =====================================================================
        // 5. APORTACIONES AL BOTE COMÚN
        // =====================================================================
        if (incomes.isNotEmpty()) {
            y += sectionSpacing
            ensureSpace(60f)
            canvas.drawText("5. ${texts.section5Title} (${incomes.size})", margin, y, sectionPaint)
            y += 14f

            incomes.forEach { inc ->
                ensureSpace(22f)
                val incRect = RectF(margin, y, pageWidth - margin, y + 20f)
                fillPaint.color = Color.parseColor("#F8FAFC")
                canvas.drawRoundRect(incRect, 4f, 4f, fillPaint)
                strokePaint.color = Color.parseColor("#E2E8F0")
                strokePaint.strokeWidth = 0.8f
                canvas.drawRoundRect(incRect, 4f, 4f, strokePaint)

                canvas.drawText(
                    "${FormatUtils.formatShortDate(inc.date, locale)}  •  ${inc.description.ifEmpty { texts.defaultPotDesc }}",
                    margin + 10f,
                    y + 14f,
                    bodyPaint
                )
                val greenIncomePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textSize = 9.5f
                    color = Color.parseColor("#047857")
                    textAlign = Paint.Align.RIGHT
                }
                canvas.drawText(
                    "+${FormatUtils.formatCurrency(inc.amount, trip.baseCurrency, locale)}",
                    pageWidth - margin - 12f,
                    y + 14f,
                    greenIncomePaint
                )
                y += 24f
            }
        }

        // =====================================================================
        // 6. DESGLOSE COMPLETO DE GASTOS CON ADJUNTOS E IMÁGENES
        // =====================================================================
        y += sectionSpacing
        ensureSpace(60f)
        val sectionIndex = if (incomes.isNotEmpty()) 6 else 5
        canvas.drawText("$sectionIndex. ${texts.section6Title} (${expenses.size})", margin, y, sectionPaint)
        y += 14f

        val partNames = participants.associate { it.id to it.name }

        expenses.sortedWith(
            compareBy<ExpenseEntity> { FormatUtils.parseFlexibleDateToIso(it.date) }
                .thenBy { it.createdAt }
        ).forEach { exp ->
            val hasAttachments = exp.photos.isNotEmpty()
            val imageUris = mutableListOf<String>()
            val nonImageUris = mutableListOf<String>()

            if (hasAttachments) {
                exp.photos.forEach { uriStr ->
                    if (isImageAttachment(context, uriStr)) {
                        imageUris.add(uriStr)
                    } else {
                        nonImageUris.add(uriStr)
                    }
                }
            }

            // Estimación de espacio para no romper la estética ni dejar textos huérfanos
            val initialSpaceNeeded = if (imageUris.isNotEmpty()) 110f else (if (nonImageUris.isNotEmpty()) 48f else 28f)
            ensureSpace(initialSpaceNeeded)

            val resolvedCat = CategoryCatalog.resolveCategoryName(exp)
            val catInfo = CategoryCatalog.getCategory(resolvedCat)
            val placeText = exp.placeName.ifEmpty { exp.notes.ifEmpty { CategoryCatalog.displayName(resolvedCat, language) } }
            val payer = if (exp.paidById == DebtCalculator.BOTE_COMUN_ID) texts.commonPotName else partNames[exp.paidById] ?: "-"

            // Fila principal del gasto: Tarjeta con borde sutil
            val rowTop = y
            val rowW = pageWidth - margin * 2
            val isBote = exp.paidById == DebtCalculator.BOTE_COMUN_ID

            // Círculo de color de la categoría
            fillPaint.color = Color.parseColor(catInfo.hexColor)
            canvas.drawCircle(margin + 12f, y + 10f, 4.5f, fillPaint)

            // Concepto / Lugar
            canvas.drawText(placeText.take(30), margin + 22f, y + 14f, bodyBoldPaint)
            val titleW = bodyBoldPaint.measureText(placeText.take(30))

            // Badge de categoría
            val badgeX = margin + 28f + titleW
            val badgeText = catInfo.name
            val badgeW = bodySubPaint.measureText(badgeText) + 12f
            fillPaint.color = Color.parseColor("#F1F5F9")
            canvas.drawRoundRect(RectF(badgeX, y + 2f, badgeX + badgeW, y + 16f), 3f, 3f, fillPaint)
            canvas.drawText(badgeText, badgeX + 6f, y + 12.5f, bodySubPaint)

            // Importe a la derecha
            val pricePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textSize = 10.5f
                color = Color.parseColor("#0F172A")
                textAlign = Paint.Align.RIGHT
            }
            canvas.drawText(FormatUtils.formatCurrency(exp.amountInBaseCurrency, trip.baseCurrency, locale), pageWidth - margin - 8f, y + 14f, pricePaint)
            y += 18f

            // Fila de metadatos del gasto (Fecha y Quién pagó)
            canvas.drawText("📅 ${FormatUtils.formatShortDate(exp.date, locale)}", margin + 22f, y + 11f, bodySubPaint)
            val dateW = bodySubPaint.measureText("📅 ${FormatUtils.formatShortDate(exp.date, locale)}")

            val payerColor = if (isBote) "#B45309" else "#334155"
            val payerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(Typeface.DEFAULT, if (isBote) Typeface.BOLD else Typeface.NORMAL)
                textSize = 8.5f
                color = Color.parseColor(payerColor)
            }
            canvas.drawText("${texts.paidByLabel}$payer", margin + 22f + dateW, y + 11f, payerPaint)

            // Si tiene notas descriptivas diferentes del lugar
            if (exp.notes.isNotBlank() && exp.notes != exp.placeName) {
                y += 13f
                canvas.drawText("${texts.notesLabel}${exp.notes.take(50)}", margin + 22f, y + 10f, bodySubPaint)
            }
            y += 16f

            // 1. Adjuntos que NO son imagen: sección 'Archivos Adjuntos' con formato 'Archivo adjunto: [Nombre]'
            if (nonImageUris.isNotEmpty()) {
                ensureSpace(14f + nonImageUris.size * 14f)
                canvas.drawText(texts.attachmentsHeader, margin + 22f, y + 11f, bodyBoldPaint)
                y += 14f
                val maxTextWidth = pageWidth - margin * 2 - 36f
                nonImageUris.forEach { nonImgUri ->
                    ensureSpace(14f)
                    val fileName = getAttachmentDisplayName(context, nonImgUri)
                    var line = "${texts.attachedFilePrefix}$fileName"
                    if (bodyPaint.measureText(line) > maxTextWidth) {
                        while (line.length > 3 && bodyPaint.measureText("$line...") > maxTextWidth) {
                            line = line.dropLast(1)
                        }
                        line = "$line..."
                    }
                    canvas.drawText(line, margin + 30f, y + 11f, bodyPaint)
                    y += 14f
                }
            }

            // 2. Adjuntos de tipo imagen: inserción centrada, proporcionada y con control de altura máxima
            if (imageUris.isNotEmpty()) {
                val maxImgW = pageWidth - (margin * 2) - 20f
                val maxImgH = (pageHeight - (margin * 2)) * 0.40f

                imageUris.forEach { imgUri ->
                    val bitmap = decodeScaledBitmap(context, imgUri, maxImgW.toInt(), maxImgH.toInt())
                    if (bitmap != null) {
                        try {
                            val bw = bitmap.width.toFloat()
                            val bh = bitmap.height.toFloat()
                            if (bw > 0 && bh > 0) {
                                val scale = minOf(maxImgW / bw, maxImgH / bh, 1.0f)
                                val drawW = bw * scale
                                val drawH = bh * scale
                                val drawX = margin + 10f + (maxImgW - drawW) / 2f

                                // Regla estricta: la imagen nunca se corta entre páginas.
                                // Si no cabe entera en el espacio restante de la página actual, salta a la siguiente.
                                ensureSpace(drawH + 16f)

                                val imgRect = RectF(drawX, y + 4f, drawX + drawW, y + 4f + drawH)
                                canvas.drawBitmap(bitmap, null, imgRect, null)

                                // Borde fino sutil para acabado de recibo/ticket limpio
                                fillPaint.style = Paint.Style.STROKE
                                fillPaint.strokeWidth = 0.8f
                                fillPaint.color = Color.parseColor("#CBD5E1")
                                canvas.drawRoundRect(imgRect, 5f, 5f, fillPaint)
                                fillPaint.style = Paint.Style.FILL

                                y += drawH + 12f
                            }
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }

            // Separador sutil entre gastos
            strokePaint.color = Color.parseColor("#E2E8F0")
            strokePaint.strokeWidth = 0.8f
            canvas.drawLine(margin + 6f, y, pageWidth - margin - 6f, y, strokePaint)
            y += 10f
        }

        drawFooter()
        pdfDocument.finishPage(currentPage)
        pdfDocument.writeTo(outputStream)
        pdfDocument.close()
    }

    private fun isImageAttachment(context: Context?, uriString: String): Boolean {
        try {
            val uri = Uri.parse(uriString)
            if (context != null && uri.scheme == "content") {
                val mimeType = context.contentResolver.getType(uri)
                if (mimeType?.startsWith("image/", ignoreCase = true) == true) {
                    return true
                }
            }
            val ext = MimeTypeMap.getFileExtensionFromUrl(uriString).lowercase()
            if (ext.isNotEmpty()) {
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                if (mime?.startsWith("image/", ignoreCase = true) == true) {
                    return true
                }
            }
        } catch (_: Exception) {}

        val lower = uriString.lowercase().substringBefore('?').substringBefore('#')
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") ||
                lower.endsWith(".webp") || lower.endsWith(".bmp") || lower.endsWith(".heic") ||
                lower.endsWith(".gif")
    }

    private fun getAttachmentDisplayName(context: Context?, uriString: String): String {
        try {
            val uri = Uri.parse(uriString)
            if (context != null && uri.scheme == "content") {
                val cursor = context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )
                cursor?.use {
                    if (it.moveToFirst()) {
                        val nameIdx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) {
                            val name = it.getString(nameIdx)
                            if (!name.isNullOrBlank()) return name
                        }
                    }
                }
            }
            val segment = uri.lastPathSegment
            if (!segment.isNullOrBlank()) {
                return segment.substringAfterLast('/')
            }
        } catch (_: Exception) {}
        return uriString.substringAfterLast('/').ifBlank { "adjunto" }
    }

    private fun openAttachmentInputStream(context: Context?, uriString: String): InputStream? {
        val uri = Uri.parse(uriString)
        return when {
            uri.scheme == "content" -> context?.contentResolver?.openInputStream(uri)
            uri.scheme == "file" || uri.scheme == null -> {
                val path = uri.path ?: uriString
                if (context == null) return null
                val targetCanonical = runCatching { File(path).canonicalPath }.getOrNull() ?: return null
                val allowedDirs = listOfNotNull(
                    runCatching { context.filesDir.canonicalPath }.getOrNull(),
                    runCatching { context.cacheDir.canonicalPath }.getOrNull()
                )
                val isInsideAppStorage = allowedDirs.any { dir ->
                    targetCanonical == dir || targetCanonical.startsWith("$dir${File.separator}")
                }
                if (!isInsideAppStorage) return null
                val file = File(targetCanonical)
                if (file.exists() && file.canRead()) file.inputStream() else null
            }
            else -> null
        }
    }

    @android.annotation.SuppressLint("ExifInterface")
    private fun decodeScaledBitmap(
        context: Context?,
        uriString: String,
        targetWidth: Int,
        targetHeight: Int
    ): Bitmap? {
        return try {
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openAttachmentInputStream(context, uriString)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOptions)
            } ?: return null

            if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) return null

            var inSampleSize = 1
            val halfH = boundsOptions.outHeight / 2
            val halfW = boundsOptions.outWidth / 2
            while ((halfH / inSampleSize) >= targetHeight && (halfW / inSampleSize) >= targetWidth) {
                inSampleSize *= 2
            }

            val decodeOptions = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }

            var decodedBitmap = openAttachmentInputStream(context, uriString)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            } ?: return null

            try {
                openAttachmentInputStream(context, uriString)?.use { stream ->
                    val exif = ExifInterface(stream)
                    val orientation = exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                    val rotation = when (orientation) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                    if (rotation != 0f) {
                        val matrix = Matrix().apply { postRotate(rotation) }
                        val rotated = Bitmap.createBitmap(
                            decodedBitmap,
                            0,
                            0,
                            decodedBitmap.width,
                            decodedBitmap.height,
                            matrix,
                            true
                        )
                        if (rotated != decodedBitmap) {
                            decodedBitmap.recycle()
                            decodedBitmap = rotated
                        }
                    }
                }
            } catch (_: Throwable) {}

            decodedBitmap
        } catch (e: Throwable) {
            Log.w("ExportImportManager", "Error al procesar imagen para PDF")
            null
        }
    }

    private fun decodeResourceScaledBitmap(
        context: Context?,
        resId: Int,
        targetWidth: Int,
        targetHeight: Int
    ): Bitmap? {
        if (context == null) return null
        return try {
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeResource(context.resources, resId, boundsOptions)
            if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) return null

            var inSampleSize = 1
            val halfH = boundsOptions.outHeight / 2
            val halfW = boundsOptions.outWidth / 2
            while ((halfH / inSampleSize) >= targetHeight && (halfW / inSampleSize) >= targetWidth) {
                inSampleSize *= 2
            }

            val decodeOptions = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeResource(context.resources, resId, decodeOptions)
        } catch (e: Throwable) {
            Log.w("ExportImportManager", "Error al decodificar recurso para PDF: $resId", e)
            null
        }
    }

    /**
     * Genera el Reporte PDF del Listado General de todos los Viajes.
     */
    fun writeAllTripsSummaryPdfReport(
        outputStream: OutputStream,
        trips: List<TripEntity>,
        participants: List<ParticipantEntity>,
        expenses: List<ExpenseEntity>,
        incomes: List<IncomeEntity>
    ) {
        val pdfDocument = PdfDocument()
        val pageWidth = 595 // A4
        val pageHeight = 842
        val margin = 36f

        var pageNumber = 1
        var currentPage = pdfDocument.startPage(
            PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
        )
        var canvas: Canvas = currentPage.canvas
        var y = margin

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 18f
            color = Color.WHITE
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textSize = 10f
            color = Color.parseColor("#E2E8F0")
        }
        val sectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 13f
            color = Color.parseColor("#0F172A")
        }
        val bodyBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 9.5f
            color = Color.parseColor("#1E293B")
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textSize = 9f
            color = Color.parseColor("#334155")
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun ensureSpace(requiredHeight: Float) {
            if (y + requiredHeight > pageHeight - margin) {
                pdfDocument.finishPage(currentPage)
                pageNumber++
                currentPage = pdfDocument.startPage(
                    PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                )
                canvas = currentPage.canvas
                y = margin
            }
        }

        // Encabezado
        fillPaint.color = Color.parseColor("#033E5C")
        canvas.drawRoundRect(RectF(margin, y, pageWidth - margin, y + 62f), 12f, 12f, fillPaint)
        canvas.drawText("TRAVEL CASH — Listado General de Viajes", margin + 16f, y + 26f, titlePaint)
        canvas.drawText(
            "Total de viajes: ${trips.size}  |  Total gastos registrados: ${expenses.size}  |  Generado: ${FormatUtils.formatShortDate(LocalDate.now().toString())}",
            margin + 16f,
            y + 46f,
            subtitlePaint
        )
        y += 78f

        val today = LocalDate.now()

        trips.forEachIndexed { idx, trip ->
            ensureSpace(105f)
            val tParts = participants.filter { it.tripId == trip.id }
            val tExps = expenses.filter { it.tripId == trip.id }
            val tIncs = incomes.filter { it.tripId == trip.id }
            val spent = tExps.sumOf { it.amountInBaseCurrency }
            val inc = tIncs.sumOf { it.amount }
            val extra = if (trip.budget != null && trip.budget > 0.0) {
                trip.budget - spent + inc
            } else {
                inc - spent
            }

            val startLocal = runCatching { LocalDate.parse(trip.startDate.take(10)) }.getOrNull()
            val endLocal = runCatching { LocalDate.parse(trip.endDate.take(10)) }.getOrNull()
            val statusStr = when {
                startLocal != null && today.isBefore(startLocal) -> "Por iniciar"
                endLocal != null && today.isAfter(endLocal) -> "Finalizado"
                else -> "En curso"
            }

            fillPaint.color = Color.parseColor("#F8FAFC")
            canvas.drawRoundRect(RectF(margin, y, pageWidth - margin, y + 88f), 10f, 10f, fillPaint)

            canvas.drawText(
                "${idx + 1}. ${trip.title}  [$statusStr]",
                margin + 12f,
                y + 20f,
                sectionPaint
            )
            canvas.drawText(
                "Fechas: ${FormatUtils.formatShortDate(trip.startDate)} - ${FormatUtils.formatShortDate(trip.endDate)}   |   Moneda: ${trip.baseCurrency}   |   Viajeros: ${tParts.size}   |   Gastos: ${tExps.size}",
                margin + 12f,
                y + 36f,
                bodyPaint
            )

            val boxW = (pageWidth - margin * 2 - 48f) / 4f
            val metrics = listOf(
                Triple("Presupuesto", trip.budget?.let { FormatUtils.formatCurrency(it, trip.baseCurrency) } ?: "Flexible", "#EFF6FF"),
                Triple("Gastado", FormatUtils.formatCurrency(spent, trip.baseCurrency), "#F1F5F9"),
                Triple("Bote Común", "+${FormatUtils.formatCurrency(inc, trip.baseCurrency)}", "#ECFDF5"),
                Triple("Saldo Extra", FormatUtils.formatSignedCurrency(extra, trip.baseCurrency), if (extra >= 0) "#D1FAE5" else "#FEE2E2")
            )
            metrics.forEachIndexed { mIdx, (mLabel, mVal, bgHex) ->
                val left = margin + 12f + mIdx * (boxW + 8f)
                fillPaint.color = Color.parseColor(bgHex)
                canvas.drawRoundRect(RectF(left, y + 46f, left + boxW, y + 80f), 6f, 6f, fillPaint)
                canvas.drawText(mLabel, left + 8f, y + 60f, bodyPaint)
                canvas.drawText(mVal, left + 8f, y + 74f, bodyBoldPaint)
            }

            y += 100f
        }

        pdfDocument.finishPage(currentPage)
        pdfDocument.writeTo(outputStream)
        pdfDocument.close()
    }

    // =========================================================================
    // 4. COPIA DE SEGURIDAD TOTAL JSON (BACKUP & RESTORE DEL ESTADO COMPLETO)
    // =========================================================================
    fun exportFullBackupJson(
        trips: List<TripEntity>,
        participants: List<ParticipantEntity>,
        expenses: List<ExpenseEntity>,
        incomes: List<IncomeEntity>,
        activeTripId: String? = null,
        themeMode: String? = null,
        language: String? = null
    ): String {
        val root = JSONObject()
        root.put("app", "Travel Cash")
        root.put("version", 2)
        root.put("exportedAt", System.currentTimeMillis())
        if (activeTripId != null) root.put("activeTripId", activeTripId)
        if (themeMode != null) root.put("themeMode", themeMode)
        if (language != null) root.put("language", language)

        val tripsArr = JSONArray()
        trips.forEach { t ->
            tripsArr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("title", t.title)
                    put("startDate", t.startDate)
                    put("endDate", t.endDate)
                    if (t.budget != null) put("budget", t.budget)
                    put("baseCurrency", t.baseCurrency)
                    if (t.headerPhotoUri != null) put("headerPhotoUri", t.headerPhotoUri)
                    put("createdAt", t.createdAt)
                }
            )
        }
        root.put("trips", tripsArr)

        val partsArr = JSONArray()
        participants.forEach { p ->
            partsArr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("tripId", p.tripId)
                    put("name", p.name)
                    put("avatarColor", p.avatarColor)
                    if (p.photoUri != null) put("photoUri", p.photoUri)
                }
            )
        }
        root.put("participants", partsArr)

        val expsArr = JSONArray()
        expenses.forEach { e ->
            val splitsArr = JSONArray()
            e.splits.forEach { s ->
                splitsArr.put(
                    JSONObject().apply {
                        put("id", s.id)
                        put("expenseId", s.expenseId)
                        put("participantId", s.participantId)
                        put("amount", s.amount)
                        put("percentage", s.percentage)
                    }
                )
            }
            val photosArr = JSONArray()
            e.photos.forEach { photosArr.put(it) }

            expsArr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("tripId", e.tripId)
                    put("amount", e.amount)
                    put("currency", e.currency)
                    put("amountInBaseCurrency", e.amountInBaseCurrency)
                    put("exchangeRate", e.exchangeRate)
                    put("category", e.category)
                    put("date", e.date)
                    put("paymentMethod", e.paymentMethod)
                    put("notes", e.notes)
                    if (e.latitude != null) put("latitude", e.latitude)
                    if (e.longitude != null) put("longitude", e.longitude)
                    put("placeName", e.placeName)
                    put("country", e.country)
                    put("originName", e.originName)
                    if (e.originLatitude != null) put("originLatitude", e.originLatitude)
                    if (e.originLongitude != null) put("originLongitude", e.originLongitude)
                    put("paidById", e.paidById)
                    put("photos", photosArr)
                    put("splits", splitsArr)
                    put("splitMode", e.splitMode)
                    if (e.prorationDays != null) put("prorationDays", e.prorationDays)
                    put("createdAt", e.createdAt)
                }
            )
        }
        root.put("expenses", expsArr)

        val incsArr = JSONArray()
        incomes.forEach { inc ->
            val contribsArr = JSONArray()
            inc.contributions.forEach { c ->
                contribsArr.put(
                    JSONObject().apply {
                        put("participantId", c.participantId)
                        put("amount", c.amount)
                        if (c.debtDiscount != null) put("debtDiscount", c.debtDiscount)
                    }
                )
            }
            incsArr.put(
                JSONObject().apply {
                    put("id", inc.id)
                    put("tripId", inc.tripId)
                    put("amount", inc.amount)
                    put("date", inc.date)
                    put("description", inc.description)
                    if (inc.basePerPerson != null) put("basePerPerson", inc.basePerPerson)
                    put("calculationMethod", inc.calculationMethod)
                    put("contributions", contribsArr)
                }
            )
        }
        root.put("incomes", incsArr)

        return root.toString(2)
    }

    fun parseFullBackupJson(jsonString: String): BackupPayload {
        val root = JSONObject(jsonString.trimStart('\uFEFF').trim())
        val dataObj = root.optJSONObject("data") ?: root

        val activeTripId = dataObj.optString("activeTripId", "").takeIf { it.isNotBlank() }
        val themeMode = dataObj.optString("themeMode", "").takeIf { it.isNotBlank() }
        val language = dataObj.optString("language", "").takeIf { it.isNotBlank() }

        val trips = mutableListOf<TripEntity>()
        val participants = mutableListOf<ParticipantEntity>()
        val expenses = mutableListOf<ExpenseEntity>()
        val incomes = mutableListOf<IncomeEntity>()

        fun parseParticipantObj(o: JSONObject, fallbackTripId: String = ""): ParticipantEntity {
            return ParticipantEntity(
                id = o.optString("id").ifBlank { "part-${UUID.randomUUID().toString().take(8)}" },
                tripId = o.optString("tripId").ifBlank { fallbackTripId },
                name = o.optString("name", "Viajero"),
                avatarColor = o.optString("avatarColor", o.optString("color", "#0066FF")),
                photoUri = if (o.has("photoUri") && !o.isNull("photoUri")) o.optString("photoUri") else null
            )
        }

        fun parseExpenseObj(o: JSONObject, fallbackTripId: String = ""): ExpenseEntity {
            val expId = o.optString("id").ifBlank { "exp-${UUID.randomUUID().toString().take(8)}" }
            val splits = mutableListOf<ExpenseSplit>()
            val sArr = o.optJSONArray("splits") ?: JSONArray()
            for (j in 0 until sArr.length()) {
                val so = sArr.optJSONObject(j) ?: continue
                splits.add(
                    ExpenseSplit(
                        id = so.optString("id").ifBlank { "$expId-s-$j" },
                        expenseId = so.optString("expenseId").ifBlank { expId },
                        participantId = so.optString("participantId"),
                        amount = so.optDouble("amount", 0.0),
                        percentage = so.optDouble("percentage", 0.0)
                    )
                )
            }
            val photos = mutableListOf<String>()
            val pArr = o.optJSONArray("photos") ?: JSONArray()
            for (j in 0 until pArr.length()) {
                photos.add(pArr.optString(j))
            }

            val amt = o.optDouble("amount", 0.0)
            val rate = o.optDouble("exchangeRate", 1.0)
            val amtBase = if (o.has("amountInBaseCurrency")) {
                o.optDouble("amountInBaseCurrency", amt)
            } else {
                round2(amt * rate)
            }

            return ExpenseEntity(
                id = expId,
                tripId = o.optString("tripId").ifBlank { fallbackTripId },
                amount = amt,
                currency = o.optString("currency", "EUR"),
                amountInBaseCurrency = amtBase,
                exchangeRate = rate,
                category = o.optString("category", "General"),
                date = o.optString("date", LocalDate.now().toString()),
                paymentMethod = o.optString("paymentMethod", "Tarjeta"),
                notes = o.optString("notes", ""),
                latitude = if (o.has("latitude") && !o.isNull("latitude")) o.optDouble("latitude") else null,
                longitude = if (o.has("longitude") && !o.isNull("longitude")) o.optDouble("longitude") else null,
                placeName = o.optString("placeName", ""),
                country = o.optString("country", ""),
                originName = o.optString("originName", ""),
                originLatitude = if (o.has("originLatitude") && !o.isNull("originLatitude")) o.optDouble("originLatitude") else null,
                originLongitude = if (o.has("originLongitude") && !o.isNull("originLongitude")) o.optDouble("originLongitude") else null,
                paidById = o.optString("paidById", ""),
                photos = photos,
                splits = splits,
                splitMode = o.optString("splitMode", "EQUAL").ifBlank { "EQUAL" },
                prorationDays = if (o.has("prorationDays") && !o.isNull("prorationDays")) o.optInt("prorationDays") else null,
                createdAt = o.optLong("createdAt", System.currentTimeMillis())
            )
        }

        fun parseIncomeObj(o: JSONObject, fallbackTripId: String = ""): IncomeEntity {
            val contribs = mutableListOf<IncomeContribution>()
            val cArr = o.optJSONArray("contributions") ?: JSONArray()
            for (j in 0 until cArr.length()) {
                val co = cArr.optJSONObject(j) ?: continue
                contribs.add(
                    IncomeContribution(
                        participantId = co.optString("participantId"),
                        amount = co.optDouble("amount", 0.0),
                        debtDiscount = if (co.has("debtDiscount") && !co.isNull("debtDiscount")) co.optDouble("debtDiscount") else null
                    )
                )
            }
            return IncomeEntity(
                id = o.optString("id").ifBlank { "inc-${UUID.randomUUID().toString().take(8)}" },
                tripId = o.optString("tripId").ifBlank { fallbackTripId },
                amount = o.optDouble("amount", 0.0),
                date = o.optString("date", LocalDate.now().toString()),
                description = o.optString("description", ""),
                basePerPerson = if (o.has("basePerPerson") && !o.isNull("basePerPerson")) o.optDouble("basePerPerson") else null,
                calculationMethod = o.optString("calculationMethod", "perPerson"),
                contributions = contribs
            )
        }

        val tripsArr = dataObj.optJSONArray("trips") ?: JSONArray().apply {
            val singleTrip = dataObj.optJSONObject("trip")
            if (singleTrip != null) {
                put(singleTrip)
            } else if (dataObj.has("title") || dataObj.has("name")) {
                put(dataObj)
            }
        }
        for (i in 0 until tripsArr.length()) {
            val o = tripsArr.optJSONObject(i) ?: continue
            val tId = o.optString("id").ifBlank { "trip-${UUID.randomUUID().toString().take(8)}" }
            trips.add(
                TripEntity(
                    id = tId,
                    title = o.optString("title", o.optString("name", "Viaje")),
                    startDate = o.optString("startDate", LocalDate.now().toString()),
                    endDate = o.optString("endDate", LocalDate.now().toString()),
                    budget = if (o.has("budget") && !o.isNull("budget")) o.optDouble("budget") else null,
                    baseCurrency = o.optString("baseCurrency", o.optString("currency", "EUR")),
                    headerPhotoUri = if (o.has("headerPhotoUri") && !o.isNull("headerPhotoUri")) o.optString("headerPhotoUri") else null,
                    createdAt = o.optLong("createdAt", System.currentTimeMillis())
                )
            )
            // Soporte adicional por si el JSON trae participantes, gastos o ingresos anidados dentro de cada viaje
            val nestedParts = o.optJSONArray("participants")
            if (nestedParts != null) {
                for (k in 0 until nestedParts.length()) {
                    nestedParts.optJSONObject(k)?.let { participants.add(parseParticipantObj(it, tId)) }
                }
            }
            val nestedExps = o.optJSONArray("expenses")
            if (nestedExps != null) {
                for (k in 0 until nestedExps.length()) {
                    nestedExps.optJSONObject(k)?.let { expenses.add(parseExpenseObj(it, tId)) }
                }
            }
            val nestedIncs = o.optJSONArray("incomes")
            if (nestedIncs != null) {
                for (k in 0 until nestedIncs.length()) {
                    nestedIncs.optJSONObject(k)?.let { incomes.add(parseIncomeObj(it, tId)) }
                }
            }
        }

        val partsArr = dataObj.optJSONArray("participants") ?: JSONArray()
        for (i in 0 until partsArr.length()) {
            partsArr.optJSONObject(i)?.let { participants.add(parseParticipantObj(it)) }
        }

        val expsArr = dataObj.optJSONArray("expenses") ?: JSONArray()
        for (i in 0 until expsArr.length()) {
            expsArr.optJSONObject(i)?.let { expenses.add(parseExpenseObj(it)) }
        }

        val incsArr = dataObj.optJSONArray("incomes") ?: JSONArray()
        for (i in 0 until incsArr.length()) {
            incsArr.optJSONObject(i)?.let { incomes.add(parseIncomeObj(it)) }
        }

        return BackupPayload(
            trips = trips,
            participants = participants,
            expenses = expenses,
            incomes = incomes,
            activeTripId = activeTripId,
            themeMode = themeMode,
            language = language
        )
    }

    /**
     * Extrae gastos desde un archivo PDF (por ejemplo reportes PDF de Travel Cash o extractos con fecha e importe)
     * o adjunta el documento PDF importado como gasto/registro en el viaje activo.
     */
    fun parseExpensesFromPdfBytes(
        pdfBytes: ByteArray,
        tripId: String,
        baseCurrency: String,
        existingParticipants: List<ParticipantEntity>
    ): List<ExpenseEntity> {
        val rawText = String(pdfBytes, Charsets.ISO_8859_1)
        val dateAmountRegex = Regex("(\\d{2}/\\d{2}/\\d{4}|\\d{4}-\\d{2}-\\d{2}).*?(\\d+[.,]\\d{2})")
        val matches = dateAmountRegex.findAll(rawText).toList()

        val payerId = existingParticipants.firstOrNull()?.id ?: DebtCalculator.BOTE_COMUN_ID
        val partIds = existingParticipants.map { it.id }
        val count = partIds.size.coerceAtLeast(1)

        val extracted = mutableListOf<ExpenseEntity>()
        matches.take(40).forEachIndexed { idx, match ->
            val rawDate = match.groupValues[1]
            val rawAmt = match.groupValues[2].replace(",", ".")
            val amount = rawAmt.toDoubleOrNull() ?: return@forEachIndexed
            if (amount <= 0.0) return@forEachIndexed

            val expId = "exp-pdf-${System.currentTimeMillis()}-$idx"
            val perPerson = round2(amount / count)
            val pct = round2(100.0 / count)
            val splits = partIds.mapIndexed { sIdx, pid ->
                val splitAmt = if (sIdx == count - 1) round2(amount - perPerson * (count - 1)) else perPerson
                ExpenseSplit(
                    id = "$expId-s-$sIdx",
                    expenseId = expId,
                    participantId = pid,
                    amount = splitAmt,
                    percentage = pct
                )
            }
            extracted.add(
                ExpenseEntity(
                    id = expId,
                    tripId = tripId,
                    amount = amount,
                    currency = baseCurrency,
                    amountInBaseCurrency = amount,
                    exchangeRate = 1.0,
                    category = "General",
                    date = FormatUtils.parseFlexibleDateToIso(rawDate),
                    paymentMethod = "Tarjeta",
                    notes = "Importado desde documento PDF",
                    placeName = "Gasto PDF #${idx + 1}",
                    paidById = payerId,
                    splits = splits,
                    createdAt = System.currentTimeMillis() + idx
                )
            )
        }
        return extracted
    }
}
