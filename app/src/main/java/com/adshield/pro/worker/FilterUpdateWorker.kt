package com.adshield.pro.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import android.os.BatteryManager
import android.os.PowerManager
import androidx.work.PeriodicWorkRequestBuilder
import com.adshield.pro.core.lists.AutoUpdateSchedule
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.adshield.pro.data.repository.AdShieldRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/**
 * Background WorkManager task that periodically updates enabled filter lists
 * and prunes expired local DNS logs according to the user's retention policy.
 */
@HiltWorker
class FilterUpdateWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: AdShieldRepository
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        repository.enforceLogRetentionPolicy()
        val updateResult = repository.updateAllEnabledFilterLists()
        return if (updateResult.isSuccess) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "adshield_pro_periodic_filter_sync"

        fun scheduleOrCancelPeriodicUpdates(
            context: Context,
            enabled: Boolean,
            intervalHours: Int
        ) {
            val workManager = WorkManager.getInstance(context)
            if (!enabled) {
                workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }

            // R6-09: the requested interval is a wish, not a schedule. Battery saver, a low
            // battery or mobile data widen it, and charging becomes a real constraint rather
            // than an ignored hint.
            val battery = context.getSystemService(BatteryManager::class.java)
            val powerManager = context.getSystemService(PowerManager::class.java)
            val plan = AutoUpdateSchedule.plan(
                requestedHours = intervalHours,
                constraints = AutoUpdateSchedule.Constraints(
                    batteryPercent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100,
                    charging = battery?.isCharging ?: false,
                    powerSaveMode = powerManager?.isPowerSaveMode ?: false
                )
            )

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .setRequiresCharging(plan.requiresCharging)
                .build()

            val request = PeriodicWorkRequestBuilder<FilterUpdateWorker>(
                plan.intervalHours.toLong(),
                TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .build()

            workManager.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
