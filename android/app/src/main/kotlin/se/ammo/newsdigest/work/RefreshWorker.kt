package se.ammo.newsdigest.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import se.ammo.newsdigest.data.DigestRepository
import se.ammo.newsdigest.widget.NewsWidget
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/** Downloads the latest digest and redraws widgets. */
class RefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val ok = withContext(Dispatchers.IO) { DigestRepository.fetch(applicationContext) } != null
    NewsWidget.updateAllWidgets(applicationContext)
    if (inputData.getBoolean(KEY_MORNING, false)) scheduleMorning(applicationContext)
    return if (ok || runAttemptCount >= 3) Result.success() else Result.retry()
  }

  companion object {
    private const val KEY_MORNING = "morning"
    private const val PERIODIC = "digest-periodic"
    private const val MORNING = "digest-morning"
    private const val NOW = "digest-now"
    private val STOCKHOLM = ZoneId.of("Europe/Stockholm")
    private val MORNING_TIME = LocalTime.of(7, 10) // digest is published at 07:00 Sweden time

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Every 3 hours + a refresh right after the 07:00 publication. Safe to call repeatedly. */
    fun schedule(context: Context) {
      val wm = WorkManager.getInstance(context)
      wm.enqueueUniquePeriodicWork(
        PERIODIC,
        ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<RefreshWorker>(3, TimeUnit.HOURS).setConstraints(network).build(),
      )
      scheduleMorning(context, ExistingWorkPolicy.KEEP)
    }

    private fun scheduleMorning(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
      val now = ZonedDateTime.now(STOCKHOLM)
      var next = now.with(MORNING_TIME)
      if (!next.isAfter(now.plusMinutes(1))) next = next.plusDays(1)
      val request = OneTimeWorkRequestBuilder<RefreshWorker>()
        .setInitialDelay(Duration.between(now, next).toMillis(), TimeUnit.MILLISECONDS)
        .setConstraints(network)
        .setInputData(workDataOf(KEY_MORNING to true))
        .build()
      WorkManager.getInstance(context).enqueueUniqueWork(MORNING, policy, request)
    }

    fun refreshNow(context: Context) {
      WorkManager.getInstance(context).enqueueUniqueWork(
        NOW,
        ExistingWorkPolicy.REPLACE,
        OneTimeWorkRequestBuilder<RefreshWorker>().setConstraints(network).build(),
      )
    }
  }
}
