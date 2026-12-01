package com.example.domain

object BackupReminderHelper {
    const val SEVEN_DAYS_MS: Long = 7L * 24L * 60L * 60L * 1000L
    const val ONE_DAY_MS: Long = 24L * 60L * 60L * 1000L

    fun isBackupOverdue(
        lastBackupMs: Long,
        lastReminderShownMs: Long,
        nowMs: Long,
        hasTrips: Boolean
    ): Boolean {
        if (!hasTrips || lastBackupMs <= 0L) return false
        val elapsedSinceBackup = nowMs - lastBackupMs
        if (elapsedSinceBackup < SEVEN_DAYS_MS) return false
        val elapsedSinceReminder = if (lastReminderShownMs > 0L) nowMs - lastReminderShownMs else Long.MAX_VALUE
        return elapsedSinceReminder >= ONE_DAY_MS
    }

    fun daysSinceLastBackup(lastBackupMs: Long, nowMs: Long): Int {
        if (lastBackupMs <= 0L || nowMs <= lastBackupMs) return 0
        return ((nowMs - lastBackupMs) / ONE_DAY_MS).toInt()
    }
}
