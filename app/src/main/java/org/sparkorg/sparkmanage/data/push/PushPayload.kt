package org.sparkorg.sparkmanage.data.push

import android.content.Context
import org.json.JSONObject
import java.util.Locale
import org.sparkorg.sparkmanage.data.SettingsRepository

/**
 * One push message received through UnifiedPush.
 *
 * The site posts its signed JSON envelope (hook `format=json`) to the
 * endpoint, and the distributor forwards the raw body unchanged:
 *
 * ```json
 * {
 *   "event": "notice.publish",
 *   "notice": {
 *     "id": 12,
 *     "title": "维护通知",
 *     "body": "今晚 23:00 …",
 *     "level": "danger",
 *     "priority": 5,
 *     "link": "https://…",
 *     "target": "all",
 *     "createdAt": "2026-12-02 09:00:00",
 *     "titleI18n": {"zh-cn": "…", "en-us": "…"},
 *     "bodyI18n":  {"zh-cn": "…", "en-us": "…"}
 *   },
 *   "sentAt": "2026-12-02T09:00:00+00:00"
 * }
 * ```
 *
 * Only an id and short display text are used: nothing here is authoritative,
 * the affected screen still refreshes itself when opened. Anything that does
 * not look like a message is dropped rather than shown, so a malformed body
 * can never crash the service.
 */
internal data class PushPayload(
    /** Stable id for de-duplication; derived from the notice id when present. */
    val id: String,
    val event: String,
    val title: String,
    val body: String,
    /** One of info / success / warn / danger. */
    val level: String,
    /** Site link the notice points at, or an empty string. */
    val link: String,
    val sentAt: String?
) {

    companion object {

        /** Event types the app is allowed to display. */
        private val ALLOWED_EVENTS = setOf(
            "notice.publish",
            "push.test",
            "forum.flag",
            "forum.approval"
        )

        /** A message with no id still needs a stable dedupe key. */
        private fun fallbackId(text: String): String =
            "h" + Integer.toHexString(text.hashCode())

        /**
         * Parses one UnifiedPush message.
         *
         * Accepts three shapes, in order:
         *  1. this site's `{event, notice}` envelope;
         *  2. an ntfy-style `{title, message}` object (when a plain ntfy topic
         *     is used instead of the UnifiedPush distributor);
         *  3. plain text (a distributor test message).
         *
         * Returns null when there is nothing worth showing.
         */
        fun parse(bytes: ByteArray, context: Context): PushPayload? {
            val text = bytes.toString(Charsets.UTF_8).trim()
            if (text.isEmpty()) return null

            val json = try {
                JSONObject(text)
            } catch (e: Exception) {
                // Plain text: show it as-is, with a generic title.
                return PushPayload(
                    id = fallbackId(text),
                    event = "text",
                    title = defaultTitle(),
                    body = text.take(MAX_BODY),
                    level = "info",
                    link = "",
                    sentAt = null
                )
            }

            val notice = json.optJSONObject("notice")
            if (notice != null) {
                val event = json.optString("event").ifBlank { "notice.publish" }
                if (event !in ALLOWED_EVENTS) return null
                val language = appLanguage(context)
                val title = localized(notice.opt("titleI18n"), language)
                    .ifBlank { localized(notice.opt("title"), language) }
                val body = localized(notice.opt("bodyI18n"), language)
                    .ifBlank { localized(notice.opt("body"), language) }
                val id = notice.optLong("id", 0L)
                    .takeIf { it > 0L }
                    ?.let { "n$it" }
                    ?: fallbackId(text)
                if (title.isBlank() && body.isBlank()) return null
                return PushPayload(
                    id = id,
                    event = event,
                    title = title.ifBlank { defaultTitle() },
                    body = body.take(MAX_BODY),
                    level = normalizeLevel(notice.optString("level")),
                    link = safeLink(notice.optString("link")),
                    sentAt = json.optString("sentAt").takeIf { it.isNotBlank() }
                )
            }

            // ntfy-style object: {"title": "...", "message": "..."}. The site's
            // bridge may also send `{event, title, body}` without a `notice`.
            val rootEvent = json.optString("event").ifBlank { "notice.publish" }
            if (rootEvent !in ALLOWED_EVENTS) return null
            val ntfyTitle = json.optString("title")
            val ntfyBody = json.optString("message").ifBlank { json.optString("body") }
            if (ntfyTitle.isNotBlank() || ntfyBody.isNotBlank()) {
                return PushPayload(
                    id = json.optString("id").ifBlank { fallbackId(text) },
                    event = rootEvent,
                    title = ntfyTitle.ifBlank { defaultTitle() },
                    body = ntfyBody.take(MAX_BODY),
                    level = normalizeLevel(json.optString("level")),
                    link = safeLink(
                        json.optString("click").ifBlank { json.optString("link") }
                    ),
                    sentAt = null
                )
            }

            return null
        }

        private const val MAX_BODY = 2000

        private fun appLanguage(context: Context): String =
            when (SettingsRepository.getAppLanguage(context)) {
                SettingsRepository.LANGUAGE_ZH -> "zh"
                SettingsRepository.LANGUAGE_EN -> "en"
                else -> if (Locale.getDefault().language.equals("zh", true)) "zh" else "en"
            }

        /** Picks the app language from a map, or accepts a plain string. */
        private fun localized(value: Any?, language: String): String {
            return when (value) {
                is String -> value
                is JSONObject -> {
                    val candidates = if (language == "zh") {
                        listOf("zh", "zh-cn", "zh-hans", "en", "en-us")
                    } else {
                        listOf("en", "en-us", "zh", "zh-cn", "zh-hans")
                    }
                    candidates.firstNotNullOfOrNull { key ->
                        value.optString(key).takeIf { it.isNotBlank() }
                    }.orEmpty()
                }
                else -> ""
            }
        }

        private fun normalizeLevel(value: String?): String =
            when (value?.lowercase(Locale.ROOT)) {
                "success", "warn", "danger" -> value.lowercase(Locale.ROOT)
                else -> "info"
            }

        /** Only http(s) links are shown; anything else stays inert. */
        private fun safeLink(value: String?): String {
            val link = value?.trim().orEmpty()
            return if (link.startsWith("https://", true) || link.startsWith("http://", true)) {
                link
            } else {
                ""
            }
        }

        private fun defaultTitle(): String = "Spark ORG"
    }
}
