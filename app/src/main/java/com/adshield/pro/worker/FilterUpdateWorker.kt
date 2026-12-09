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
import com.adshield.pro.core.eval.BackgroundWorkLog
import com.adshield.pro.core.eval.WorkDiagnostics
import com.adshield.pro.core.eval.WorkRetryPolicy
import com.adshield.pro.core.eval.WorkSchedulingAdvice
import com.adshield.pro.core.eval.WorkWindowPolicy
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
        // R8-07: one window rule decides whether this run may touch the network at all.
        val reading = applicationContext.readWorkWindow()
        val window = WorkWindowPolicy.decide(reading, workIsHeavy = true)
        if (!window.mayRun) {
            BackgroundWorkLog.diagnostics.record("filter-sync", WorkDiagnostics.Outcome.DEFERRED, window.reason)
            return Result.retry()
        }

        repository.enforceLogRetentionPolicy()
        val updateResult = repository.updateAllEnabledFilterLists()
        if (updateResult.isSuccess) {
            BackgroundWorkLog.diagnostics.record(
                "filter-sync",
                WorkDiagnostics.Outcome.SUCCESS,
                "${updateResult.getOrDefault(0)} source(s) updated"
            )
            return Result.success()
        }

        // R8-08: a deleted list or a 404 must not be retried forever.
        val message = updateResult.exceptionOrNull()?.message ?: "Unknown error"
        val httpCode = Regex("HTTP (\\d{3})").find(message)?.groupValues?.get(1)?.toIntOrNull()
        val retry = WorkRetryPolicy.decide(message, runAttemptCount, httpCode)
        BackgroundWorkLog.diagnostics.record(
            "filter-sync",
            if (retry.action == WorkRetryPolicy.Action.RETRY) WorkDiagnostics.Outcome.RETRIED else WorkDiagnostics.Outcome.ABANDONED,
            retry.reason
        )
        return if (retry.action == WorkRetryPolicy.Action.RETRY) Result.retry() else Result.failure()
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

            // R8-09: the same mapping the workers consult, so the request and the runtime agree.
            val scheduling = WorkSchedulingAdvice.constraintsFor(
                kind = WorkSchedulingAdvice.WorkKind.FILTER_SYNC,
                reading = context.readWorkWindow(),
                decision = WorkWindowPolicy.decide(
                    context.readWorkWindow(),
                    workIsHeavy = true
                )
            )
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(
                    if (scheduling.requiresUnmeteredNetwork) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .setRequiresBatteryNotLow(scheduling.requiresBatteryNotLow)
                .setRequiresCharging(scheduling.requiresCharging)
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
