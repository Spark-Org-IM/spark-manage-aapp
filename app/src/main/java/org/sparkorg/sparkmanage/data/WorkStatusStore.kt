package org.sparkorg.sparkmanage.data

import android.content.Context

/**
 * The operator's current availability, used to decide whether a push event
 * should raise a system notification.
 *
 * The value only controls interruption; every event is still stored in
 * [AdminInboxStore] regardless of the mode.
 */
object WorkStatusStore {

    private const val PREFS_NAME = "spark_work_status"
    private const val KEY_STATUS = "status"

    enum class Status(val storageValue: String) {
        WORK("work"),
        BUSY("busy"),
        REST("rest"),
        DND("dnd");

        companion object {
            fun fromStorage(value: String?): Status =
                values().firstOrNull { it.storageValue == value } ?: WORK
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun get(context: Context): Status =
        Status.fromStorage(prefs(context).getString(KEY_STATUS, null))

    fun set(context: Context, status: Status) {
        prefs(context).edit().putString(KEY_STATUS, status.storageValue).apply()
    }

    /**
     * Whether an event of [event] may raise a system notification in the
     * current mode.
     *
     * WORK shows everything. BUSY and REST only interrupt for moderation
     * events (reports, approvals, published notices). DND never interrupts.
     * The system notification permission and Do Not Disturb are checked
     * separately by [org.sparkorg.sparkmanage.data.push.PushNotifications].
     */
    fun allowsNotification(context: Context, event: String): Boolean =
        when (get(context)) {
            Status.WORK -> true
            Status.BUSY, Status.REST -> event in IMPORTANT_EVENTS
            Status.DND -> false
        }

    private val IMPORTANT_EVENTS = setOf(
        "forum.flag",
        "forum.approval",
        "notice.publish"
    )
}
