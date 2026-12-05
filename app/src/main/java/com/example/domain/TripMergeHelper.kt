package com.example.domain

import com.example.data.model.ExpenseEntity
import com.example.data.model.IncomeEntity
import com.example.data.model.ParticipantEntity
import com.example.data.model.TripEntity
import com.example.util.ExportImportManager
import com.example.util.TripPackage
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToLong

data class MergedTripDelta(
    val updatedTrip: TripEntity?,
    val updatedParticipants: List<ParticipantEntity>,
    val newParticipants: List<ParticipantEntity>,
    val newExpenses: List<ExpenseEntity>,
    val newIncomes: List<IncomeEntity>
) {
    val totalAddedItems: Int
        get() = newParticipants.size + newExpenses.size + newIncomes.size
}

object TripMergeHelper {

    fun mergeMissingTripData(
        existingTrip: TripEntity,
        existingParticipants: List<ParticipantEntity>,
        existingExpenses: List<ExpenseEntity>,
        existingIncomes: List<IncomeEntity>,
        importedPackage: TripPackage
    ): MergedTripDelta {
        val targetTripId = existingTrip.id

        // 1. Completar metadatos faltantes del viaje sin sobreescribir lo existente
        val mergedBudget = existingTrip.budget ?: importedPackage.trip.budget
        val mergedHeaderPhoto = if (existingTrip.headerPhotoUri.isNullOrBlank()) {
            importedPackage.trip.headerPhotoUri
        } else {
            existingTrip.headerPhotoUri
        }
        val updatedTrip = if (
            mergedBudget != existingTrip.budget ||
            mergedHeaderPhoto != existingTrip.headerPhotoUri
        ) {
            existingTrip.copy(
                budget = mergedBudget,
                headerPhotoUri = mergedHeaderPhoto
            )
        } else {
            null
        }

        // 2. Emparejar o añadir participantes faltantes
        val existingById = existingParticipants.associateBy { it.id }
        val existingByNormName = existingParticipants.associateBy {
            ExportImportManager.normalizeTripName(it.name)
        }

        val participantIdMap = mutableMapOf<String, String>()
        val newParticipants = mutableListOf<ParticipantEntity>()
        val updatedParticipants = mutableListOf<ParticipantEntity>()

        importedPackage.participants.forEach { impPart ->
            val matched = existingById[impPart.id]
                ?: existingByNormName[ExportImportManager.normalizeTripName(impPart.name)]
            if (matched != null) {
                participantIdMap[impPart.id] = matched.id
                if (matched.photoUri.isNullOrBlank() && !impPart.photoUri.isNullOrBlank()) {
                    updatedParticipants.add(matched.copy(photoUri = impPart.photoUri))
                }
            } else {
                val newPartId = "part-${UUID.randomUUID().toString().take(8)}"
                participantIdMap[impPart.id] = newPartId
                newParticipants.add(
                    impPart.copy(
                        id = newPartId,
                        tripId = targetTripId
                    )
                )
            }
        }

        // 3. Añadir gastos que falten (comparando por ID o por conteo 1-a-1 de firma semántica,
        // para no descartar gastos legítimos idénticos como dos cafés iguales en el mismo día)
        val existingExpIds = existingExpenses.map { it.id }.toSet()
        val remainingExpSigCounts = existingExpenses
            .groupingBy { expenseSignature(it) }
            .eachCount()
            .toMutableMap()
        val newExpenses = mutableListOf<ExpenseEntity>()

        importedPackage.expenses.forEach { impExp ->
            val sig = expenseSignature(impExp)
            if (impExp.id in existingExpIds) {
                val cur = remainingExpSigCounts[sig] ?: 0
                if (cur > 0) remainingExpSigCounts[sig] = cur - 1
                return@forEach
            }
            val remaining = remainingExpSigCounts[sig] ?: 0
            if (remaining > 0) {
                remainingExpSigCounts[sig] = remaining - 1
            } else {
                val newExpId = "exp-${UUID.randomUUID().toString().take(8)}"
                val remappedPaidBy = if (impExp.paidById == DebtCalculator.BOTE_COMUN_ID) {
                    DebtCalculator.BOTE_COMUN_ID
                } else {
                    participantIdMap[impExp.paidById] ?: impExp.paidById
                }
                val remappedSplits = impExp.splits.mapIndexed { idx, split ->
                    split.copy(
                        id = "$newExpId-s-$idx",
                        expenseId = newExpId,
                        participantId = participantIdMap[split.participantId] ?: split.participantId
                    )
                }
                newExpenses.add(
                    impExp.copy(
                        id = newExpId,
                        tripId = targetTripId,
                        paidById = remappedPaidBy,
                        splits = remappedSplits
                    )
                )
            }
        }

        // 4. Añadir aportaciones al bote que falten (conteo 1-a-1)
        val existingIncIds = existingIncomes.map { it.id }.toSet()
        val remainingIncSigCounts = existingIncomes
            .groupingBy { incomeSignature(it) }
            .eachCount()
            .toMutableMap()
        val newIncomes = mutableListOf<IncomeEntity>()

        importedPackage.incomes.forEach { impInc ->
            val sig = incomeSignature(impInc)
            if (impInc.id in existingIncIds) {
                val cur = remainingIncSigCounts[sig] ?: 0
                if (cur > 0) remainingIncSigCounts[sig] = cur - 1
                return@forEach
            }
            val remaining = remainingIncSigCounts[sig] ?: 0
            if (remaining > 0) {
                remainingIncSigCounts[sig] = remaining - 1
            } else {
                val newIncId = "inc-${UUID.randomUUID().toString().take(8)}"
                val remappedContribs = impInc.contributions.map { c ->
                    c.copy(participantId = participantIdMap[c.participantId] ?: c.participantId)
                }
                newIncomes.add(
                    impInc.copy(
                        id = newIncId,
                        tripId = targetTripId,
                        contributions = remappedContribs
                    )
                )
            }
        }

        return MergedTripDelta(
            updatedTrip = updatedTrip,
            updatedParticipants = updatedParticipants,
            newParticipants = newParticipants,
            newExpenses = newExpenses,
            newIncomes = newIncomes
        )
    }

    private fun expenseSignature(exp: ExpenseEntity): String {
        val roundedAmount = (exp.amount * 100.0).roundToLong()
        return listOf(
            exp.date.trim(),
            roundedAmount.toString(),
            exp.currency.trim().uppercase(Locale.ROOT),
            exp.category.trim().lowercase(Locale.ROOT),
            exp.notes.trim().lowercase(Locale.ROOT),
            exp.placeName.trim().lowercase(Locale.ROOT)
        ).joinToString("|")
    }

    private fun incomeSignature(inc: IncomeEntity): String {
        val roundedAmount = (inc.amount * 100.0).roundToLong()
        return listOf(
            inc.date.trim(),
            roundedAmount.toString(),
            inc.description.trim().lowercase(Locale.ROOT)
        ).joinToString("|")
    }
}
