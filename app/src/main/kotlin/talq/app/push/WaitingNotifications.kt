package talq.app.push

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import talq.app.appContainer
import java.util.concurrent.TimeUnit

/**
 * The notifications (their server numbers) that were taken down on this phone: swiped off, tapped, or read here. The
 * server may have them still, and they must not come back after a restart ([PushRegistrar.putBackWaiting]). Numbers
 * only, per account of the phone; what the server has dropped is forgotten at the next look.
 */
object TakenDown {
    private const val PREFS = "notifications_taken"
    private const val MOST = 500

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(slot: String) = "taken@$slot"

    @Synchronized
    fun of(context: Context, slot: String): Set<Long> =
        prefs(context).getString(key(slot), null).orEmpty().split(',').mapNotNullTo(LinkedHashSet()) { it.toLongOrNull() }

    @Synchronized
    fun add(context: Context, slot: String, nids: Collection<Long>) {
        val before = of(context, slot)
        if (!before.containsAll(nids)) store(context, slot, before + nids)
    }

    @Synchronized
    fun forget(context: Context, slot: String, nids: Collection<Long>) {
        if (nids.isNotEmpty()) store(context, slot, of(context, slot) - nids.toSet())
    }

    @Synchronized
    fun clear(context: Context, slot: String) = prefs(context).edit().remove(key(slot)).apply()

    private fun store(context: Context, slot: String, nids: Set<Long>) =
        prefs(context).edit().putString(key(slot), nids.sorted().takeLast(MOST).joinToString(",")).apply()
}

/** The phone has started, TalQ has been updated, or the user has swiped a notification off. Not exported: only the system sends these. */
class WaitingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> WaitingWorker.start(context)
            ACTION_SWIPED -> {
                val nid = intent.getLongExtra(EXTRA_NID, 0L)
                if (nid > 0) TakenDown.add(context, intent.getStringExtra(EXTRA_SLOT).orEmpty(), listOf(nid))
            }
        }
    }

    companion object {
        private const val ACTION_SWIPED = "talq.app.push.SWIPED"
        private const val EXTRA_NID = "talq.nid"
        private const val EXTRA_SLOT = "talq.slot"

        fun swiped(context: Context, nid: Long, slot: String): PendingIntent = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, WaitingReceiver::class.java)
                .setAction(ACTION_SWIPED)
                // Extras do not tell two intents apart.
                .setData(Uri.Builder().scheme("talq").authority("notification").appendPath(nid.toString()).appendPath(slot).build())
                .putExtra(EXTRA_NID, nid)
                .putExtra(EXTRA_SLOT, slot),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

/** Puts the waiting notifications up again once there is a network ([PushRegistrar.putBackWaiting]). */
class WaitingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Main) {
        val done = applicationContext.appContainer.pushRegistrar.putBackWaiting(everyAccount = true)
        if (done || runAttemptCount >= MAX_RUNS) Result.success() else Result.retry()
    }

    companion object {
        private const val TAG = "TalqPush"
        private const val MAX_RUNS = 6
        private const val BACKOFF_SECONDS = 30L

        fun start(context: Context) {
            val request = OneTimeWorkRequestBuilder<WaitingWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
            try {
                WorkManager.getInstance(context).enqueueUniqueWork("talq.waiting", ExistingWorkPolicy.REPLACE, request)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "the work for waiting notifications could not be started", e)
            }
        }
    }
}
