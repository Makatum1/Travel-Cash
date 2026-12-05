package com.example

import com.example.data.model.ExpenseEntity
import com.example.data.model.ExpenseSplit
import com.example.data.model.IncomeContribution
import com.example.data.model.IncomeEntity
import com.example.data.model.ParticipantEntity
import com.example.data.model.TripEntity
import com.example.domain.TripMergeHelper
import com.example.util.TripPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class TripMergeHelperTest {

    @Test
    fun `mergeMissingTripData adds only missing participants expenses and incomes without duplicating or losing local data`() {
        val existingTrip = TripEntity(
            id = "local-trip-1",
            title = "Camino de Invierno",
            startDate = "2026-08-01",
            endDate = "2026-08-10",
            budget = null,
            baseCurrency = "EUR"
        )
        val localP1 = ParticipantEntity(id = "local-p1", tripId = "local-trip-1", name = "Ana", avatarColor = "#0066FF")
        val localExpSame = ExpenseEntity(
            id = "local-e1",
            tripId = "local-trip-1",
            amount = 25.0,
            currency = "EUR",
            amountInBaseCurrency = 25.0,
            exchangeRate = 1.0,
            category = "Restaurantes y Comida",
            date = "2026-08-01",
            paymentMethod = "Tarjeta",
            notes = "Cena",
            placeName = "Mesón",
            paidById = "local-p1",
            splits = listOf(ExpenseSplit("local-e1-s0", "local-e1", "local-p1", 25.0, 100.0))
        )
        val localExpNewer = ExpenseEntity(
            id = "local-e2",
            tripId = "local-trip-1",
            amount = 12.0,
            currency = "EUR",
            amountInBaseCurrency = 12.0,
            exchangeRate = 1.0,
            category = "Café y Bebidas",
            date = "2026-08-03",
            paymentMethod = "Efectivo",
            notes = "Desayuno nuevo en móvil",
            placeName = "Bar",
            paidById = "local-p1",
            splits = listOf(ExpenseSplit("local-e2-s0", "local-e2", "local-p1", 12.0, 100.0))
        )

        val importedTrip = existingTrip.copy(id = "cloud-trip-1", budget = 800.0)
        val cloudP1 = ParticipantEntity(id = "cloud-p1", tripId = "cloud-trip-1", name = "Ana", avatarColor = "#0066FF", photoUri = "file://ana.jpg")
        val cloudP2Missing = ParticipantEntity(id = "cloud-p2", tripId = "cloud-trip-1", name = "Luis", avatarColor = "#10B981")

        // Same semantic expense as localExpSame (should NOT be duplicated)
        val cloudExpSame = localExpSame.copy(
            id = "cloud-e1",
            tripId = "cloud-trip-1",
            paidById = "cloud-p1",
            splits = listOf(ExpenseSplit("cloud-e1-s0", "cloud-e1", "cloud-p1", 25.0, 100.0))
        )
        // Missing expense from cloud (should be added and remapped)
        val cloudExpMissing = ExpenseEntity(
            id = "cloud-e3",
            tripId = "cloud-trip-1",
            amount = 40.0,
            currency = "EUR",
            amountInBaseCurrency = 40.0,
            exchangeRate = 1.0,
            category = "Alojamiento",
            date = "2026-08-02",
            paymentMethod = "Tarjeta",
            notes = "Albergue",
            placeName = "Albergue Municipal",
            paidById = "cloud-p2",
            splits = listOf(
                ExpenseSplit("cloud-e3-s0", "cloud-e3", "cloud-p1", 20.0, 50.0),
                ExpenseSplit("cloud-e3-s1", "cloud-e3", "cloud-p2", 20.0, 50.0)
            )
        )
        val cloudIncMissing = IncomeEntity(
            id = "cloud-i1",
            tripId = "cloud-trip-1",
            amount = 100.0,
            date = "2026-08-01",
            description = "Bote común",
            basePerPerson = 50.0,
            contributions = listOf(
                IncomeContribution("cloud-p1", 50.0, 0.0),
                IncomeContribution("cloud-p2", 50.0, 0.0)
            )
        )

        val delta = TripMergeHelper.mergeMissingTripData(
            existingTrip = existingTrip,
            existingParticipants = listOf(localP1),
            existingExpenses = listOf(localExpSame, localExpNewer),
            existingIncomes = emptyList(),
            importedPackage = TripPackage(
                trip = importedTrip,
                participants = listOf(cloudP1, cloudP2Missing),
                expenses = listOf(cloudExpSame, cloudExpMissing),
                incomes = listOf(cloudIncMissing)
            )
        )

        assertNotNull(delta.updatedTrip)
        assertEquals(800.0, delta.updatedTrip!!.budget!!, 0.01)
        assertEquals(1, delta.updatedParticipants.size)
        assertEquals("file://ana.jpg", delta.updatedParticipants[0].photoUri)

        assertEquals(1, delta.newParticipants.size)
        assertEquals("Luis", delta.newParticipants[0].name)
        assertEquals("local-trip-1", delta.newParticipants[0].tripId)
        val newLuisId = delta.newParticipants[0].id

        assertEquals(1, delta.newExpenses.size)
        assertEquals("Albergue", delta.newExpenses[0].notes)
        assertEquals("local-trip-1", delta.newExpenses[0].tripId)
        assertEquals(newLuisId, delta.newExpenses[0].paidById)
        assertEquals("local-p1", delta.newExpenses[0].splits[0].participantId)
        assertEquals(newLuisId, delta.newExpenses[0].splits[1].participantId)

        assertEquals(1, delta.newIncomes.size)
        assertEquals("local-trip-1", delta.newIncomes[0].tripId)
        assertEquals(3, delta.totalAddedItems)
    }

    @Test
    fun `mergeMissingTripData preserves second legitimate identical expense`() {
        val existingTrip = TripEntity("local-trip-1", "Lisboa", "2026-07-01", "2026-07-03", null, "EUR")
        val importedTrip = TripEntity("cloud-trip-1", "Lisboa", "2026-07-01", "2026-07-03", null, "EUR")
        val localP1 = ParticipantEntity("local-p1", "local-trip-1", "Ana", "#0066FF")
        val cloudP1 = ParticipantEntity("cloud-p1", "cloud-trip-1", "Ana", "#0066FF")

        val coffee1Local = ExpenseEntity(
            id = "e-local-1",
            tripId = "local-trip-1",
            amount = 3.5,
            currency = "EUR",
            amountInBaseCurrency = 3.5,
            exchangeRate = 1.0,
            category = "Comida",
            date = "2026-07-01",
            paymentMethod = "Efectivo",
            notes = "Café",
            paidById = "local-p1",
            splits = listOf(ExpenseSplit("s1", "e-local-1", "local-p1", 3.5, 100.0))
        )
        val coffee1Cloud = coffee1Local.copy(
            id = "e-cloud-1",
            tripId = "cloud-trip-1",
            paidById = "cloud-p1",
            splits = listOf(ExpenseSplit("sc1", "e-cloud-1", "cloud-p1", 3.5, 100.0))
        )
        val coffee2Cloud = coffee1Local.copy(
            id = "e-cloud-2",
            tripId = "cloud-trip-1",
            paidById = "cloud-p1",
            splits = listOf(ExpenseSplit("sc2", "e-cloud-2", "cloud-p1", 3.5, 100.0))
        )

        val delta = TripMergeHelper.mergeMissingTripData(
            existingTrip = existingTrip,
            existingParticipants = listOf(localP1),
            existingExpenses = listOf(coffee1Local),
            existingIncomes = emptyList(),
            importedPackage = TripPackage(
                trip = importedTrip,
                participants = listOf(cloudP1),
                expenses = listOf(coffee1Cloud, coffee2Cloud),
                incomes = emptyList()
            )
        )

        assertEquals(1, delta.newExpenses.size)
        assertEquals(3.5, delta.newExpenses[0].amount, 0.001)
    }
}
