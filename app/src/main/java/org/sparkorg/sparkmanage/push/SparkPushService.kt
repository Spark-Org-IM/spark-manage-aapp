package org.sparkorg.sparkmanage.push

import org.sparkorg.sparkmanage.data.AdminInboxStore
import org.sparkorg.sparkmanage.data.AppLog
import org.sparkorg.sparkmanage.data.push.PushManager
import org.sparkorg.sparkmanage.data.push.PushNotifications
import org.sparkorg.sparkmanage.data.push.PushPayload
import org.sparkorg.sparkmanage.data.push.PushStore
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * Receives UnifiedPush events from the distributor.
 *
 * Declared in the manifest with the `org.unifiedpush.android.connector.PUSH_EVENT`
 * action and not exported: only the distributor (through the framework) and
 * this app's own broadcasts reach it.
 */
class SparkPushService : PushService() {

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        if (instance != PushManager.INSTANCE) return
        PushStore.setEndpoint(this, endpoint.url, endpoint.temporary)
        PushStore.setEnabled(this, true)
        PushStore.setLastError(this, null)
        // Creates/refreshes the outbound hook on the site off the main thread.
        PushManager.requestSync(this)
    }

    override fun onMessage(message: PushMessage, instance: String) {
        if (instance != PushManager.INSTANCE) return
        val payload = PushPayload.parse(message.content, this) ?: return

        // Every event reaches the local inbox first, even when the current
        // work status silences its notification or the distributor redelivers.
        AdminInboxStore.add(
            this,
            AdminInboxStore.Item(
                id = payload.id,
                event = payload.event,
                title = payload.title,
                body = payload.body,
                receivedAt = System.currentTimeMillis(),
                read = false,
                target = inboxTarget(payload.event),
                link = payload.link
            )
        )

        // Distributors can redeliver; one banner per notice id is enough.
        if (PushStore.isSeen(this, payload.id)) return
        PushStore.remember(this, payload.id)
        PushStore.markMessageReceived(this)
        PushNotifications.show(this, payload)
    }

    /** Inbox rows route reports and notices to their management screens. */
    private fun inboxTarget(event: String): String = when (event) {
        "forum.flag", "forum.approval" -> AdminInboxStore.Target.FLAGS
        "notice.publish" -> AdminInboxStore.Target.NOTICES
        else -> AdminInboxStore.Target.HOME
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        if (instance != PushManager.INSTANCE) return
        AppLog.w(TAG, "Registration failed: $reason")
        PushStore.setLastError(this, "registration_failed:$reason")
    }

    override fun onUnregistered(instance: String) {
        if (instance != PushManager.INSTANCE) return
        PushStore.clearEndpoint(this)
        val hookId = PushStore.hookId(this)
        PushStore.setHook(this, 0, null)
        if (hookId > 0L) {
            PushManager.requestHookDelete(this, hookId)
        }
    }

    override fun onTempUnavailable(instance: String) {
        if (instance != PushManager.INSTANCE) return
        AppLog.w(TAG, "Distributor temporarily unavailable")
    }

    private companion object {
        const val TAG = "SparkPushService"
    }
}
