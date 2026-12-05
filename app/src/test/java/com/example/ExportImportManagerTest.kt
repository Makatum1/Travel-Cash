package com.example

import com.example.data.model.ExpenseEntity
import com.example.data.model.ExpenseSplit
import com.example.data.model.IncomeContribution
import com.example.data.model.IncomeEntity
import com.example.data.model.ParticipantEntity
import com.example.data.model.TripEntity
import com.example.domain.DebtCalculator
import com.example.util.ExportImportManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExportImportManagerTest {

    private fun sampleData(): Triple<List<TripEntity>, List<ParticipantEntity>, Pair<List<ExpenseEntity>, List<IncomeEntity>>> {
        val trip1 = TripEntity(
            id = "trip-1",
            title = "París",
            startDate = "2026-05-01",
            endDate = "2026-05-05",
            budget = 1000.0,
            baseCurrency = "EUR"
        )
        val trip2 = TripEntity(
            id = "trip-2",
            title = "París",
            startDate = "2026-06-01",
            endDate = "2026-06-03",
            budget = null,
            baseCurrency = "EUR"
        )
        val p1 = ParticipantEntity(id = "p1", tripId = "trip-1", name = "Alejandro", avatarColor = "#0066FF")
        val p2 = ParticipantEntity(id = "p2", tripId = "trip-1", name = "María", avatarColor = "#10B981")
        val p3 = ParticipantEntity(id = "p3", tripId = "trip-2", name = "Carlos", avatarColor = "#F59E0B")

        val exp1 = ExpenseEntity(
            id = "e1",
            tripId = "trip-1",
            amount = 50.0,
            currency = "EUR",
            amountInBaseCurrency = 50.0,
            exchangeRate = 1.0,
            category = "Restaurantes y Comida",
            date = "2026-05-02",
            paymentMethod = "Tarjeta",
            notes = "Cena",
            placeName = "Bistro",
            paidById = "p1",
            splits = listOf(
                ExpenseSplit("e1-s1", "e1", "p1", 25.0, 50.0),
                ExpenseSplit("e1-s2", "e1", "p2", 25.0, 50.0)
            )
        )
        val exp2 = ExpenseEntity(
            id = "e2",
            tripId = "trip-1",
            amount = 20.0,
            currency = "EUR",
            amountInBaseCurrency = 20.0,
            exchangeRate = 1.0,
            category = "Transporte",
            date = "2026-05-02",
            paymentMethod = "Bote Común",
            notes = "Metro",
            paidById = DebtCalculator.BOTE_COMUN_ID,
            splits = listOf(
                ExpenseSplit("e2-s1", "e2", "p1", 10.0, 50.0),
                ExpenseSplit("e2-s2", "e2", "p2", 10.0, 50.0)
            )
        )
        val inc1 = IncomeEntity(
            id = "i1",
            tripId = "trip-1",
            amount = 60.0,
            date = "2026-05-01",
            description = "Bote inicial",
            basePerPerson = 30.0,
            contributions = listOf(
                IncomeContribution("p1", 30.0, 0.0),
                IncomeContribution("p2", 30.0, 0.0)
            )
        )
        return Triple(listOf(trip1, trip2), listOf(p1, p2, p3), Pair(listOf(exp1, exp2), listOf(inc1)))
    }

    @Test
    fun `export single trip as JSON and reimport succeeds`() {
        val (trips, parts, expsAndIncs) = sampleData()
        val trip1 = trips.first()
        val json = ExportImportManager.exportFullBackupJson(
            trips = listOf(trip1),
            participants = parts.filter { it.tripId == trip1.id },
            expenses = expsAndIncs.first.filter { it.tripId == trip1.id },
            incomes = expsAndIncs.second.filter { it.tripId == trip1.id }
        )

        val imported = ExportImportManager.readTripsFromBytes(json.toByteArray(Charsets.UTF_8))
        assertEquals(1, imported.size)
        assertEquals("París", imported[0].trip.title)
        assertEquals(2, imported[0].participants.size)
        assertEquals(2, imported[0].expenses.size)
        assertEquals(1, imported[0].incomes.size)
    }

    @Test
    fun `export single trip as ZIP and reimport succeeds`() {
        val (trips, parts, expsAndIncs) = sampleData()
        val trip1 = trips.first()
        val baos = ByteArrayOutputStream()
        ExportImportManager.writeTripsToZip(
            outputStream = baos,
            tripsToExport = listOf(trip1),
            allParticipants = parts,
            allExpenses = expsAndIncs.first,
            allIncomes = expsAndIncs.second
        )

        val imported = ExportImportManager.readTripsFromZip(ByteArrayInputStream(baos.toByteArray()))
        assertEquals(1, imported.size)
        assertEquals("París", imported[0].trip.title)
        assertEquals(2, imported[0].participants.size)
        assertEquals(2, imported[0].expenses.size)
        assertEquals(1, imported[0].incomes.size)
    }

    @Test
    fun `export all trips including duplicate titles as ZIP and reimport succeeds`() {
        val (trips, parts, expsAndIncs) = sampleData()
        val baos = ByteArrayOutputStream()
        ExportImportManager.writeTripsToZip(
            outputStream = baos,
            tripsToExport = trips,
            allParticipants = parts,
            allExpenses = expsAndIncs.first,
            allIncomes = expsAndIncs.second
        )

        val imported = ExportImportManager.readTripsFromZip(ByteArrayInputStream(baos.toByteArray()))
        assertEquals(2, imported.size)
        assertEquals(2, imported[0].participants.size)
        assertEquals(1, imported[1].participants.size)
    }

    @Test
    fun `import handles UTF8 BOM and empty input safely`() {
        val (trips, parts, expsAndIncs) = sampleData()
        val trip1 = trips.first()
        val jsonWithBom = "\uFEFF" + ExportImportManager.exportFullBackupJson(
            trips = listOf(trip1),
            participants = parts.filter { it.tripId == trip1.id },
            expenses = expsAndIncs.first.filter { it.tripId == trip1.id },
            incomes = expsAndIncs.second.filter { it.tripId == trip1.id }
        )

        val imported = ExportImportManager.readTripsFromBytes(jsonWithBom.toByteArray(Charsets.UTF_8))
        assertEquals(1, imported.size)
        assertTrue(ExportImportManager.readTripsFromBytes(ByteArray(0)).isEmpty())
    }

    @Test
    fun `normalizeTripName ignores case, accents and surrounding spaces`() {
        assertEquals("paris", ExportImportManager.normalizeTripName("París"))
        assertEquals("paris", ExportImportManager.normalizeTripName("  paris  "))
        assertEquals("paris", ExportImportManager.normalizeTripName("PARÍS"))
        assertEquals("malaga", ExportImportManager.normalizeTripName("Málaga"))
        assertEquals("Viaje a roma", ExportImportManager.capitalizeTripName("  viaje a roma "))
    }

    @Test
    fun `exportFullBackupJson and parseFullBackupJson preserve splitMode`() {
        val (trips, parts, expsAndIncs) = sampleData()
        val trip1 = trips.first()
        val expExact = expsAndIncs.first[0].copy(splitMode = "EXACT")
        val expPct = expsAndIncs.first[1].copy(splitMode = "PERCENTAGE")
        val json = ExportImportManager.exportFullBackupJson(
            trips = listOf(trip1),
            participants = parts.filter { it.tripId == trip1.id },
            expenses = listOf(expExact, expPct),
            incomes = expsAndIncs.second.filter { it.tripId == trip1.id }
        )
        val restored = ExportImportManager.parseFullBackupJson(json)
        assertEquals("EXACT", restored.expenses.first { it.id == expExact.id }.splitMode)
        assertEquals("PERCENTAGE", restored.expenses.first { it.id == expPct.id }.splitMode)
    }

    @Test
    fun `zero percent and zero exact amount splits are preserved in serialization and debt calculation`() {
        val (trips, parts, expsAndIncs) = sampleData()
        val trip1 = trips.first()
        val tripParts = parts.filter { it.tripId == trip1.id }
        val expZeroPct = expsAndIncs.first[0].copy(
            id = "e-zero-pct",
            amount = 100.0,
            amountInBaseCurrency = 100.0,
            splitMode = "PERCENTAGE",
            splits = listOf(
                ExpenseSplit("e-zero-pct-s0", "e-zero-pct", "p1", 100.0, 100.0),
                ExpenseSplit("e-zero-pct-s1", "e-zero-pct", "p2", 0.0, 0.0)
            )
        )

        val json = ExportImportManager.exportFullBackupJson(
            trips = listOf(trip1),
            participants = tripParts,
            expenses = listOf(expZeroPct),
            incomes = emptyList()
        )
        val restored = ExportImportManager.parseFullBackupJson(json)
        val restoredExp = restored.expenses.first()
        assertEquals(2, restoredExp.splits.size)
        val p2Split = restoredExp.splits.first { it.participantId == "p2" }
        assertEquals(0.0, p2Split.amount, 0.001)
        assertEquals(0.0, p2Split.percentage, 0.001)

        val debtResult = DebtCalculator.calculateDebtBalances(tripParts, listOf(restoredExp), emptyList())
        val p1Balance = debtResult.participantBalances.first { it.participantId == "p1" }
        val p2Balance = debtResult.participantBalances.first { it.participantId == "p2" }
        assertEquals(0.0, p1Balance.netBalance, 0.01)
        assertEquals(0.0, p2Balance.netBalance, 0.01)
    }

    @Test
    fun `generateTripExpensesCsv neutralizes spreadsheet formula injection`() {
        val (trips, parts, expsAndIncs) = sampleData()
        val trip1 = trips.first()
        val evilExp = expsAndIncs.first[0].copy(
            placeName = "=CMD|' /C calc'!A0",
            notes = "+SUM(1,2)",
            category = "@evil"
        )
        val csv = ExportImportManager.generateTripExpensesCsv(
            trip = trip1,
            participants = parts.filter { it.tripId == trip1.id },
            expenses = listOf(evilExp)
        )
        assertTrue(csv.contains("'=CMD"))
        assertTrue(csv.contains("'+SUM"))
        assertTrue(csv.contains("'@evil"))
    }

    @Test(expected = SecurityException::class)
    fun `readTripsFromBytes rejects zip slip traversal entries`() {
        val baos = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zipOut ->
            zipOut.putNextEntry(java.util.zip.ZipEntry("../evil.json"))
            zipOut.write("{}".toByteArray())
            zipOut.closeEntry()
        }
        ExportImportManager.readTripsFromBytes(baos.toByteArray())
    }

    @Test
    fun `zip export and import roundtrips local photos and receipts`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val sampleBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
        val receiptFile = java.io.File(context.cacheDir, "test_receipt.jpg").apply {
            writeBytes(sampleBytes)
        }
        val avatarFile = java.io.File(context.cacheDir, "test_avatar.png").apply {
            writeBytes(byteArrayOf(0x09, 0x08, 0x07))
        }
        try {
            val (trips, parts, expsAndIncs) = sampleData()
            val trip1 = trips.first()
            val trip1Parts = parts.filter { it.tripId == trip1.id }.mapIndexed { idx, p ->
                if (idx == 0) p.copy(photoUri = android.net.Uri.fromFile(avatarFile).toString()) else p
            }
            val trip1Exps = expsAndIncs.first.filter { it.tripId == trip1.id }.mapIndexed { idx, e ->
                if (idx == 0) e.copy(photos = listOf(android.net.Uri.fromFile(receiptFile).toString())) else e
            }
            val trip1Incs = expsAndIncs.second.filter { it.tripId == trip1.id }

            val baos = ByteArrayOutputStream()
            ExportImportManager.writeTripsToZip(
                outputStream = baos,
                tripsToExport = listOf(trip1),
                allParticipants = trip1Parts,
                allExpenses = trip1Exps,
                allIncomes = trip1Incs,
                context = context
            )

            val restored = ExportImportManager.readTripsFromBytes(baos.toByteArray(), context)
            assertEquals(1, restored.size)
            val restoredAvatarUri = restored[0].participants[0].photoUri
            val restoredReceiptUri = restored[0].expenses[0].photos.firstOrNull()
            assertTrue(restoredAvatarUri != null && restoredAvatarUri.contains("imported_media"))
            assertTrue(restoredReceiptUri != null && restoredReceiptUri.contains("imported_media"))

            val restoredReceiptFile = java.io.File(android.net.Uri.parse(restoredReceiptUri).path!!)
            assertTrue(restoredReceiptFile.exists())
            assertTrue(sampleBytes.contentEquals(restoredReceiptFile.readBytes()))
        } finally {
            receiptFile.delete()
            avatarFile.delete()
        }
    }

    @Test
    fun `legacy zip without media folder imports cleanly with context`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val (trips, parts, expsAndIncs) = sampleData()
        val trip1 = trips.first()
        val baos = ByteArrayOutputStream()
        ExportImportManager.writeTripsToZip(
            outputStream = baos,
            tripsToExport = listOf(trip1),
            allParticipants = parts.filter { it.tripId == trip1.id },
            allExpenses = expsAndIncs.first.filter { it.tripId == trip1.id },
            allIncomes = expsAndIncs.second.filter { it.tripId == trip1.id },
            context = null
        )

        val restored = ExportImportManager.readTripsFromBytes(baos.toByteArray(), context)
        assertEquals(1, restored.size)
        assertEquals(trip1.title, restored[0].trip.title)
    }

    @Test
    fun `exchange rate returns null when currency is unknown instead of assuming 1`() {
        val unknown = com.example.util.CurrencyCatalog.getExchangeRateOrNull("XYZ", "EUR")
        assertEquals(null, unknown)
        val same = com.example.util.CurrencyCatalog.getExchangeRateOrNull("USD", "USD")
        assertEquals(1.0, same!!, 0.0001)
    }

    @Test
    fun `csv import reads all participants before splitting and reports rejected rows`() {
        val mapping = com.example.util.CsvColumnMapping(
            dateColIndex = 0,
            placeColIndex = 1,
            amountColIndex = 2,
            currencyColIndex = 3,
            paidByColIndex = 4
        )
        val rows = listOf(
            listOf("01/05/2026", "Cena", "40.00", "EUR", "Ana"),
            listOf("fecha-mala", "Taxi", "15.00", "EUR", "Luis"),
            listOf("02/05/2026", "Regalo", "-5.00", "EUR", "Ana"),
            listOf("03/05/2026", "Raro", "20.00", "XYZ", "Luis"),
            listOf("04/05/2026", "Museo", "20.00", "EUR", "Luis")
        )
        val result = ExportImportManager.convertRowsToEntitiesDetailed(
            tripId = "trip-csv-test",
            baseCurrency = "EUR",
            existingParticipants = emptyList(),
            rows = rows,
            mapping = mapping
        )

        assertEquals(2, result.newParticipants.size) // Solo Ana y Luis, sin "Viajero principal" fantasma
        assertEquals(2, result.newExpenses.size)
        assertEquals(2, result.newExpenses[0].splits.size)
        assertEquals(20.0, result.newExpenses[0].splits[0].amount, 0.01)
        assertEquals(3, result.rejectedRows.size)
        assertEquals(3, result.rejectedRows[0].rowNumber) // Fila 2 de datos = fila 3 del CSV
        assertEquals(4, result.rejectedRows[1].rowNumber)
        assertEquals(5, result.rejectedRows[2].rowNumber)
    }
}
