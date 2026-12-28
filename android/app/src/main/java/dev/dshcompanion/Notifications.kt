/** Local notifications, the foreground service holding the event stream, and notification actions. */
package dev.dshcompanion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

private const val SERVICE = "service"
private const val APPROVALS = "approvals"
private const val FAILURES = "failures"
private const val SERVICE_ID = 1
private const val ITEM_ID = 2

const val EXTRA_SESSION = "sessionId"
const val EXTRA_APPROVAL = "approvalId"

class Notifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannels(listOf(
            NotificationChannel(SERVICE, "Connection", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(APPROVALS, "Approval needed", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(FAILURES, "Task failed", NotificationManager.IMPORTANCE_DEFAULT),
        ))
    }

    private fun open(sessionId: String?, approvalId: String?): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setData(Uri.parse("dsh://open/${sessionId.orEmpty()}/${approvalId.orEmpty()}"))
            .putExtra(EXTRA_SESSION, sessionId).putExtra(EXTRA_APPROVAL, approvalId)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun builder(channel: String) = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_mark)
        .setOnlyAlertOnce(true)

    fun service(text: String): Notification = builder(SERVICE)
        .setContentTitle("DSH Pocket")
        .setContentText(text)
        .setContentIntent(open(null, null))
        .setOngoing(true)
        .build()

    fun updateService(text: String) = manager.notify(SERVICE_ID, service(text))

    fun approval(approval: Approval, actionable: Boolean) {
        val detail = listOfNotNull(approval.reason, approval.detail).joinToString("\n")
        val builder = builder(APPROVALS)
            .setContentTitle("Approval needed: ${approval.toolName}")
            .setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail.take(1_000)))
            .setContentIntent(open(approval.parentSessionId ?: approval.sessionId, approval.id))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        // Buttons only when the whole of one exact tool call is known.
        if (actionable && approval.callId != null && approval.detail != null && !approval.detailTruncated && detail.length <= 1_000) {
            builder.addAction(action(approval.id, "reject", "Reject"))
            builder.addAction(action(approval.id, "allow-once", "Allow once"))
        }
        manager.notify(approval.id, ITEM_ID, builder.build())
    }

    private fun action(approvalId: String, decision: String, label: String): Notification.Action {
        val intent = Intent(context, DecisionReceiver::class.java)
            .setData(Uri.parse("dsh://decide/$approvalId/$decision"))
            .putExtra(EXTRA_APPROVAL, approvalId).putExtra("decision", decision)
        val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(null, label, pending).setAuthenticationRequired(true).build()
    }

    fun cancelApproval(approvalId: String) = manager.cancel(approvalId, ITEM_ID)

    fun keepOnlyApprovals(ids: Set<String>) = manager.activeNotifications
        .filter { it.notification.channelId == APPROVALS && it.tag !in ids }
        .forEach { manager.cancel(it.tag, it.id) }

    fun failure(status: SessionStatus) = manager.notify(status.sessionId, ITEM_ID, builder(FAILURES)
        .setContentTitle("Task failed")
        .setContentText(status.errorMessage ?: "The Agent failed.")
        .setStyle(Notification.BigTextStyle().bigText(status.errorMessage ?: "The Agent failed."))
        .setContentIntent(open(status.sessionId, null))
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setAutoCancel(true)
        .build())

    fun cancelFailure(sessionId: String) = manager.cancel(sessionId, ITEM_ID)

    fun notDelivered(approvalId: String, message: String) = manager.notify(approvalId, ITEM_ID, builder(APPROVALS)
        .setContentTitle("Decision not delivered")
        .setContentText(message)
        .setStyle(Notification.BigTextStyle().bigText(message))
        .setContentIntent(open(null, null))
        .setAutoCancel(true)
        .build())

    fun cancelAll() = manager.cancelAll()
}

class EventService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var url: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as CompanionApp
        ServiceCompat.startForeground(this, SERVICE_ID, app.notifier.service(statusText(app.link.value)), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        val target = app.connection.value?.url
        if (target == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (target != url || job?.isActive != true) {
            url = target
            job?.cancel()
            job = scope.launch {
                launch {
                    app.link.collect {
                        app.notifier.updateService(statusText(it))
                    }
                }
                app.watch()
            }
        }
        return START_STICKY
    }

    private fun statusText(state: LinkState): String {
        if (state.link != Link.READY) return state.problem ?: "Connecting…"
        val host = (application as CompanionApp).connection.value?.let { Uri.parse(it.url).host }.orEmpty()
        return "Listening for approvals on ${tailnetName(host) ?: host}"
    }

    override fun onDestroy() {
        scope.cancel()
    }
}

class DecisionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as CompanionApp
        val approvalId = intent.getStringExtra(EXTRA_APPROVAL) ?: return
        val decision = intent.getStringExtra("decision") ?: return
        val result = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                withTimeout(8_000) { app.decide(approvalId, decision) }
                app.notifier.cancelApproval(approvalId)
            } catch (e: Exception) {
                val gone = e is ApiException && (e.status == 404 || e.status == 409)
                app.notifier.notDelivered(approvalId, if (gone) "This request is no longer available." else describe(e))
            } finally {
                result.finish()
            }
        }
    }
}
