package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local inbox for management events received through UnifiedPush.
 *
 * Every event is stored here before any notification decision is made, so a
 * silenced event (BUSY / REST / DND) can still be read later. The newest 200
 * events are kept in one JSON array inside SharedPreferences; the payload is
 * only titles and short bodies, never tokens or message bodies that the app
 * did not already display.
 */
internal object AdminInboxStore {

    private const val PREFS_NAME = "spark_admin_inbox"
    private const val KEY_ITEMS = "items"
    private const val LIMIT = 200

    /** Routes an inbox row to the matching management screen. */
    object Target {
        const val FLAGS = "flags"
        const val NOTICES = "notices"
        const val HOME = "home"
    }

    data class Item(
        val id: String,
        val event: String,
        val title: String,
        val body: String,
        val receivedAt: Long,
        val read: Boolean,
        val target: String,
        val link: String
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Stores [item] at the top, replacing an older row with the same id. */
    fun add(context: Context, item: Item) {
        synchronized(this) {
            val items = load(context).toMutableList()
            items.removeAll { it.id == item.id }
            items.add(0, item)
            while (items.size > LIMIT) {
                items.removeAt(items.size - 1)
            }
            save(context, items)
        }
    }

    fun items(context: Context): List<Item> = synchronized(this) { load(context) }

    fun unreadCount(context: Context): Int =
        synchronized(this) { load(context).count { !it.read } }

    fun markRead(context: Context, id: String) {
        synchronized(this) {
            val items = load(context).toMutableList()
            val index = items.indexOfFirst { it.id == id }
            if (index < 0 || items[index].read) return
            items[index] = items[index].copy(read = true)
            save(context, items)
        }
    }

    fun markAllRead(context: Context) {
        synchronized(this) {
            val items = load(context)
            if (items.none { !it.read }) return
            save(context, items.map { if (it.read) it else it.copy(read = true) })
        }
    }

    fun clear(context: Context) {
        synchronized(this) {
            prefs(context).edit().remove(KEY_ITEMS).apply()
        }
    }

    private fun load(context: Context): List<Item> {
        val text = prefs(context).getString(KEY_ITEMS, null) ?: return emptyList()
        val array = try {
            JSONArray(text)
        } catch (e: Exception) {
            return emptyList()
        }
        val items = ArrayList<Item>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            items.add(
                Item(
                    id = obj.optString("id"),
                    event = obj.optString("event"),
                    title = obj.optString("title"),
                    body = obj.optString("body"),
                    receivedAt = obj.optLong("receivedAt", 0L),
                    read = obj.optBoolean("read", false),
                    target = obj.optString("target", Target.HOME),
                    link = obj.optString("link")
                )
            )
        }
        return items
    }

    private fun save(context: Context, items: List<Item>) {
        val array = JSONArray()
        for (item in items) {
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("event", item.event)
                    put("title", item.title)
                    put("body", item.body)
                    put("receivedAt", item.receivedAt)
                    put("read", item.read)
                    put("target", item.target)
                    put("link", item.link)
                }
            )
        }
        prefs(context).edit().putString(KEY_ITEMS, array.toString()).apply()
    }
}
