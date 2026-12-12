package it.coscienza.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import it.coscienza.core.AppConfig
import it.coscienza.core.CoreLog
import it.coscienza.core.CycleResult
import java.util.concurrent.TimeUnit

/** Default Mode Network in background: un pensiero spontaneo per ciclo, nei limiti del tetto giornaliero. */
class DmnWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as CoscienzaApp).container
        val cfg = container.config
        if (!cfg.bool("DEFAULT_MODE_NETWORK.enabled", true) || !cfg.bool("DEFAULT_MODE_NETWORK.background_enabled", false)) return Result.success()
        if (container.licenseStatus() !is it.coscienza.core.LicenseStatus.Activated) return Result.success()
        return try {
            val asm = container.core()
            val r = asm.engine.thinkEndogenously()
            asm.saveLimiterState()
            CoreLog.i("DMN in background: ${r::class.java.simpleName}")
            if (r is CycleResult.Failed) Result.retry() else Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            CoreLog.e("DMN in background fallito: ${e.message}")
            Result.success()
        }
    }
}

object DmnScheduler {
    private const val NAME = "dmn_background"

    fun apply(context: Context, config: AppConfig) {
        val wm = WorkManager.getInstance(context)
        if (!config.bool("DEFAULT_MODE_NETWORK.background_enabled", false)) {
            wm.cancelUniqueWork(NAME)
            return
        }
        val minutes = config.int("DEFAULT_MODE_NETWORK.background_period_minutes", 60).coerceAtLeast(15).toLong()
        val req = PeriodicWorkRequestBuilder<DmnWorker>(minutes, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .build()
        wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
    }
}
