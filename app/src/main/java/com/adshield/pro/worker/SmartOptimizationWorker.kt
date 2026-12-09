package com.adshield.pro.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.adshield.pro.MainActivity
import com.adshield.pro.R
import com.adshield.pro.data.local.preferences.UserPreferencesRepository
import com.adshield.pro.domain.model.JunkCleanMode
import com.adshield.pro.core.eval.BackgroundWorkLog
import com.adshield.pro.core.events.AlertDeliveryPolicy
import com.adshield.pro.core.events.AlertSeverityMap
import com.adshield.pro.core.events.NotificationChannelPlan
import com.adshield.pro.core.events.NotificationPermissionAdvice
import com.adshield.pro.core.rules.QuietHoursPolicy
import com.adshield.pro.core.eval.IdleMaintenancePlan
import com.adshield.pro.core.eval.WorkDiagnostics
import com.adshield.pro.core.eval.WorkSchedulingAdvice
import com.adshield.pro.core.eval.WorkWindowPolicy
import com.adshield.pro.engine.optimizer.RuleBasedOptimizationPredictor
import com.adshield.pro.engine.optimizer.SystemOptimizerEngine
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

@HiltWorker
class SmartOptimizationWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val optimizerEngine: SystemOptimizerEngine,
    private val preferencesRepository: UserPreferencesRepository
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val settings = preferencesRepository.getSettingsSnapshot()
        if (!settings.smartAutoOptimizeEnabled) {
            return Result.success()
        }

        // 1. Never interfere with an active gaming session
        if (optimizerEngine.isGamingSessionActive()) {
            return Result.success()
        }

        // 2. R8-10: one window rule for battery, heat, battery saver and connectivity.
        val reading = applicationContext.readWorkWindow()
        val window = WorkWindowPolicy.decide(reading, workIsHeavy = true)
        if (!window.mayRun) {
            BackgroundWorkLog.diagnostics.record("maintenance", WorkDiagnostics.Outcome.DEFERRED, window.reason)
            optimizerEngine.runAutoBatteryOptimize()
            return Result.success()
        }

        // 3. R8-11: only the steps that fit the run's time budget are attempted.
        val plan = IdleMaintenancePlan.plan()

        // 4. Automatically clean only safe, AdShield-owned temporary files
        val scanReport = if (IdleMaintenancePlan.Step.SAFE_JUNK_CLEAN in plan.stepsToRun) {
            optimizerEngine.scanJunkFiles(
                mode = JunkCleanMode.DEEP_SCAN,
                excludedPaths = settings.excludedJunkPaths
            )
        } else {
            null
        }
        if (scanReport != null && scanReport.safeAutoCleanBytes > 0L) {
            optimizerEngine.executeJunkClean(
                candidates = scanReport.candidates,
                mode = JunkCleanMode.SCHEDULED_CLEAN,
                autoOnly = true
            )
        }

        // 5. Trim expired DNS cache entries & expired SQLite logs safely
        if (IdleMaintenancePlan.Step.RAM_TRIM in plan.stepsToRun ||
            IdleMaintenancePlan.Step.RETENTION_SWEEP in plan.stepsToRun
        ) {
            optimizerEngine.optimizeRam()
        }
        BackgroundWorkLog.diagnostics.record("maintenance", WorkDiagnostics.Outcome.SUCCESS, plan.explanation)

        // 5. Notify user only if storage is low or large user-confirmable junk is detected
        val storage = optimizerEngine.readStorageMetrics()
        val confirmableBytes = scanReport?.confirmationRequiredBytes ?: 0L
        if (storage.isLowStorage || confirmableBytes >= 25L * 1024L * 1024L) {
            // R9-07: quiet hours and focus sessions apply to maintenance alerts too.
            val kind = if (storage.isLowStorage) {
                AlertSeverityMap.Kind.LOW_STORAGE
            } else {
                AlertSeverityMap.Kind.MAINTENANCE_DONE
            }
            val minuteOfDay = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
            val delivery = AlertDeliveryPolicy.decide(
                AlertDeliveryPolicy.Input(
                    kind = kind,
                    minuteOfDay = minuteOfDay,
                    quietHoursEnabled = settings.quietHoursEnabled,
                    quietWindow = QuietHoursPolicy.Window(settings.quietHoursStartMinute, settings.quietHoursEndMinute)
                )
            )
            if (delivery.delivered) {
                postMaintenanceRecommendationNotification(
                    isLowStorage = storage.isLowStorage,
                    availableStorageBytes = storage.availableBytes,
                    confirmableJunkBytes = confirmableBytes
                )
            } else {
                BackgroundWorkLog.diagnostics.record(
                    "maintenance",
                    WorkDiagnostics.Outcome.DEFERRED,
                    delivery.reason
                )
            }
        }

        return Result.success()
    }

    private fun postMaintenanceRecommendationNotification(
        isLowStorage: Boolean,
        availableStorageBytes: Long,
        confirmableJunkBytes: Long
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            // R9-10: a denied permission is recorded and explained, not swallowed.
            val advice = NotificationPermissionAdvice.advice(Build.VERSION.SDK_INT, granted)
            if (!advice.shouldPost) {
                BackgroundWorkLog.diagnostics.record(
                    "maintenance",
                    WorkDiagnostics.Outcome.DEFERRED,
                    advice.note
                )
                return
            }
        }

        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // R9-09: same channel definition the VPN service uses.
            val planned = NotificationChannelPlan.channel(NotificationChannelPlan.MAINTENANCE)
            val channel = NotificationChannel(
                OPTIMIZER_CHANNEL_ID,
                planned?.title ?: "Smart Optimizer Maintenance",
                planned?.importance ?: NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = planned?.description ?: "Alerts when device storage is low or manual file cleanup is recommended"
            }
            nm.createNotificationChannel(channel)
        }

        val openIntent = Intent(appContext, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            appContext,
            202,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val message = if (isLowStorage) {
            "Low storage detected (${RuleBasedOptimizationPredictor.formatBytes(availableStorageBytes)} free). Open AdShield Optimizer to review cleanable files."
        } else {
            "${RuleBasedOptimizationPredictor.formatBytes(confirmableJunkBytes)} in large/duplicate files can be reviewed in Junk Cleaner."
        }

        val notification = NotificationCompat.Builder(appContext, OPTIMIZER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_logo)
            .setContentTitle("AdShield Smart Optimizer")
            .setContentText(message)
            // R8-12: what background work actually did, in one line.
            .setSubText(BackgroundWorkLog.diagnostics.summary())
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        nm.notify(OPTIMIZER_NOTIFICATION_ID, notification)
    }

    companion object {
        private const val WORK_NAME = "adshield_smart_auto_optimization_work"
        private const val OPTIMIZER_CHANNEL_ID = "adshield_optimizer_channel"
        private const val OPTIMIZER_NOTIFICATION_ID = 4202

        fun scheduleOrCancelSmartMaintenance(
            context: Context,
            enabled: Boolean,
            intervalHours: Int
        ) {
            val workManager = WorkManager.getInstance(context)
            if (!enabled) {
                workManager.cancelUniqueWork(WORK_NAME)
                return
            }

            // Same mapping as filter sync, so maintenance and sync ask for the same conditions.
            val reading = context.readWorkWindow()
            val scheduling = WorkSchedulingAdvice.constraintsFor(
                kind = WorkSchedulingAdvice.WorkKind.MAINTENANCE,
                reading = reading,
                decision = WorkWindowPolicy.decide(reading, workIsHeavy = true)
            )
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(scheduling.requiresBatteryNotLow)
                .setRequiresCharging(scheduling.requiresCharging)
                .build()

            val request = PeriodicWorkRequestBuilder<SmartOptimizationWorker>(
                repeatInterval = intervalHours.coerceIn(6, 168).toLong(),
                repeatIntervalTimeUnit = TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .build()

            workManager.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
