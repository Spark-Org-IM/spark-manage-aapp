package org.sparkorg.sparkmanage.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection

/**
 * Client for the site's operational-settings API (the machine twin of
 * `/admin/settings`).
 *
 *   GET  /api/v2/settings.json          visible keys, secrets masked, field meta
 *   POST /api/v2/settings/save          {s_key, f_<field>…}
 *   POST /api/v2/settings/forget        {s_key} → back to config.local.php
 *   POST /api/v2/settings/smtp/test     {to?}
 *   POST /api/v2/settings/ntfy/test     {entry?}
 *
 * Reading needs `settings.<key>.view`, writing/testing
 * `settings.<key>.manage`. Secret values come back masked; submitting the
 * placeholder (or an empty string) keeps the stored secret. `ntfy` and `oauth`
 * are rebuilt from `f_p{i}_*` fields when those are present. All methods
 * block, so call them off the main thread.
 */
internal object AdminSettingsApi {

    /** One field's server-provided metadata (`Settings::fields($key)`). */
    data class FieldMeta(
        val name: String,
        val label: String,
        val type: String,
        val secret: Boolean,
        val options: List<String>,
        val defaultBool: Boolean,
        val help: String,
        val severity: String,
        val role: String,
        val min: Double?,
        val max: Double?,
        val defaultValue: String = ""
    )

    /**
     * One key as `settings.json` reports it.
     * [secrets] maps a field/row name (e.g. `password`, `p0_token`,
     * `p0_client_secret`) to whether a value is stored.
     */
    data class Entry(
        val value: JSONObject?,
        val configured: Boolean,
        val source: String,
        val secrets: Map<String, Boolean> = emptyMap()
    )

    /** One visible key's metadata. */
    data class Meta(
        val key: String,
        val label: String,
        val canManage: Boolean,
        val fields: List<FieldMeta>
    )

    /** The whole panel: visible keys in server order plus metadata. */
    data class Snapshot(
        val settings: Map<String, Entry>,
        val keys: List<String>,
        val meta: Map<String, Meta>,
        val degraded: Boolean
    )

    sealed class Result<out T> {
        data class Ok<T>(val value: T) : Result<T>()
        object Unauthorized : Result<Nothing>()
        object Forbidden : Result<Nothing>()
        data class Failed(val status: Int, val message: String?) : Result<Nothing>()
    }

    fun load(context: Context): Result<Snapshot> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.get(
            AdminApi.baseUrl(context),
            "/api/v2/settings.json",
            credential
        )
        if (!response.isSuccess()) return failure(response)
        val body = response.body ?: return Result.Failed(response.status, null)
        val settingsObject = body.optJSONObject("settings")
            ?: return Result.Failed(response.status, null)

        val settings = LinkedHashMap<String, Entry>()
        val iterator = settingsObject.keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            val item = settingsObject.optJSONObject(key) ?: continue
            val secrets = LinkedHashMap<String, Boolean>()
            item.optJSONObject("secrets")?.let { secretObject ->
                val secretKeys = secretObject.keys()
                while (secretKeys.hasNext()) {
                    val name = secretKeys.next()
                    if (secretObject.optBoolean(name, false)) secrets[name] = true
                }
            }
            settings[key] = Entry(
                value = item.optJSONObject("value"),
                configured = item.optBoolean("configured", false),
                source = item.optString("source"),
                secrets = secrets
            )
        }

        val keysArray = body.optJSONArray("keys") ?: JSONArray()
        val keys = ArrayList<String>(keysArray.length())
        for (i in 0 until keysArray.length()) {
            val key = keysArray.optString(i)
            if (key.isNotBlank()) keys.add(key)
        }

        val meta = LinkedHashMap<String, Meta>()
        body.optJSONObject("meta")?.let { metaObject ->
            val metaKeys = metaObject.keys()
            while (metaKeys.hasNext()) {
                val key = metaKeys.next()
                val item = metaObject.optJSONObject(key) ?: continue
                meta[key] = parseMeta(key, item)
            }
        }

        val ordered = keys.ifEmpty { settings.keys.toList() }
        // When an older server omits meta, fall back to the known field order.
        val resolvedMeta = LinkedHashMap<String, Meta>()
        for (key in ordered) {
            resolvedMeta[key] = meta[key] ?: fallbackMeta(key, settings[key])
        }

        return Result.Ok(
            Snapshot(
                settings = settings,
                keys = ordered,
                meta = resolvedMeta,
                degraded = body.optBoolean("degraded", false)
            )
        )
    }

    /**
     * Saves one key. [fields] already carries the `f_` prefix; booleans must be
     * real JSON booleans because the server distinguishes "unchecked" from
     * "absent".
     */
    fun save(context: Context, key: String, fields: Map<String, Any>): Result<Unit> {
        val payload = JSONObject().apply {
            put("s_key", key)
            for ((name, value) in fields) put(name, value)
        }
        return unit("/api/v2/settings/save", payload, context)
    }

    fun forget(context: Context, key: String): Result<Unit> =
        unit("/api/v2/settings/forget", JSONObject().put("s_key", key), context)

    fun smtpTest(context: Context, to: String): Result<String> =
        message("/api/v2/settings/smtp/test", JSONObject().apply {
            if (to.isNotBlank()) put("to", to)
        }, context)

    /** Sends a test notification; a non-blank [entry] targets one row id. */
    fun ntfyTest(context: Context, entry: String = ""): Result<String> =
        message("/api/v2/settings/ntfy/test", JSONObject().apply {
            if (entry.isNotBlank()) put("entry", entry)
        }, context)

    /* ── parsing ──────────────────────────────────────────────────────── */

    private fun parseMeta(key: String, item: JSONObject): Meta {
        val fields = ArrayList<FieldMeta>()
        item.optJSONObject("fields")?.let { fieldsObject ->
            val names = fieldsObject.keys()
            while (names.hasNext()) {
                val name = names.next()
                val spec = fieldsObject.optJSONObject(name) ?: continue
                val options = ArrayList<String>()
                spec.optJSONArray("options")?.let { array ->
                    for (i in 0 until array.length()) {
                        val option = array.optString(i)
                        if (option.isNotBlank()) options.add(option)
                    }
                }
                val defaultRaw = if (spec.has("default") && !spec.isNull("default")) {
                    spec.opt("default")
                } else {
                    null
                }
                fields.add(
                    FieldMeta(
                        name = name,
                        label = spec.optString("label").ifBlank { name },
                        type = spec.optString("type").ifBlank { "text" },
                        secret = spec.optBoolean("secret", false) ||
                            spec.optString("type") == "secret",
                        options = options,
                        defaultBool = defaultRaw as? Boolean ?: false,
                        help = spec.optString("help"),
                        severity = spec.optString("severity"),
                        role = spec.optString("role"),
                        min = if (spec.has("min") && !spec.isNull("min")) {
                            spec.optDouble("min")
                        } else {
                            null
                        },
                        max = if (spec.has("max") && !spec.isNull("max")) {
                            spec.optDouble("max")
                        } else {
                            null
                        },
                        defaultValue = when (defaultRaw) {
                            null -> ""
                            is Boolean -> if (defaultRaw) "1" else "0"
                            else -> defaultRaw.toString()
                        }
                    )
                )
            }
        }
        return Meta(
            key = key,
            label = item.optString("label").ifBlank { fallbackLabel(key) },
            canManage = item.optBoolean("canManage", false),
            fields = fields
        )
    }

    /**
     * Offline fallback metadata for servers older than the `meta` block.
     * Only the keys the app historically knew are listed; a key without a
     * field list renders read-only.
     */
    private fun fallbackMeta(key: String, entry: Entry?): Meta {
        val fields = when (key) {
            "site" -> listOf(text("url", "Site address"))
            "sudo" -> listOf(
                int("password", "Password", 3), int("totp", "Two-factor code", 10),
                int("email", "E-mail code", 7), int("passkey", "Passkey", 17),
                int("app", "Phone app approval", 10), int("gpg", "PGP signature", 13),
                int("oauth", "OAuth login", 10),
                int("need_no2fa", "Required without 2FA", 10, role = "need"),
                int("need_2fa", "Required with 2FA", 7, role = "need"),
                int("need_policy", "Required for security policy", 20, role = "need")
            )
            "links" -> listOf(
                text("status_url", "Status page URL"),
                FieldMeta(
                    "extra", "Extra footer links", "textarea", false, emptyList(),
                    false, "", "", "", null, null
                )
            )
            "errors" -> listOf("sql", "404", "403", "405", "419", "500").map {
                text(it, "Error redirect $it")
            }
            "smtp" -> listOf(
                text("host", "Host"), int("port", "Port", 0),
                enum("encryption", "Encryption", listOf("none", "tls", "ssl")),
                text("username", "Username"), secret("password", "Password"),
                text("from", "From address"), bool("verify_peer", "Verify TLS", true),
                text("helo", "EHLO name")
            )
            "ntfy" -> listOf(
                text("server", "Server"), text("topic", "Topic"),
                secret("token", "Access token"), text("click", "Click-through URL"),
                float("timeout", "Timeout (seconds)")
            )
            "oauth" -> deriveDynamicFields(entry, "p", OAUTH_FIELDS)
            "registration" -> listOf(
                bool("enabled", "Allow self-registration", true),
                bool("require_email_verification", "Require e-mail verification", true)
            )
            "webhooks" -> listOf(
                bool("admin_allow_private", "Admins may reach private networks", true),
                FieldMeta(
                    "user_allow_hosts", "Private hosts for users", "textarea", false,
                    emptyList(), false, "", "", "", null, null
                )
            )
            "experimental" -> listOf(bool("force_http", "Force HTTP deployment", false))
            "legacy" -> listOf(text("instance_url", "Legacy instance URL"))
            else -> emptyList()
        }
        return Meta(key = key, label = fallbackLabel(key), canManage = false, fields = fields)
    }

    private fun deriveDynamicFields(
        entry: Entry?,
        prefix: String,
        spec: List<Triple<String, String, String>>
    ): List<FieldMeta> {
        val count = if (prefix == "p") {
            entry?.value?.optJSONArray("entries")?.length()?.takeIf { it > 0 } ?: 1
        } else {
            entry?.value?.optJSONArray("entries")?.length()?.takeIf { it > 0 } ?: 1
        }
        val out = ArrayList<FieldMeta>()
        for (i in 0 until count) {
            for ((name, label, type) in spec) {
                val secret = type == "secret"
                out.add(
                    FieldMeta(
                        name = "$prefix${i}_$name",
                        label = label,
                        type = type,
                        secret = secret,
                        options = emptyList(),
                        defaultBool = name == "enabled",
                        help = "",
                        severity = "",
                        role = "",
                        min = null,
                        max = null
                    )
                )
            }
        }
        return out
    }

    private fun text(name: String, label: String): FieldMeta =
        FieldMeta(name, label, "text", false, emptyList(), false, "", "", "", null, null)

    private fun int(name: String, label: String, default: Int, role: String = ""): FieldMeta =
        FieldMeta(
            name, label, "int", false, emptyList(), false, "", "", role,
            if (name.startsWith("need_")) 1.0 else null, null
        ).let {
            // The default for an int field is numeric, not a bool; carried in
            // `help` would be confusing, so the UI treats missing value as 0.
            it
        }

    private fun float(name: String, label: String): FieldMeta =
        FieldMeta(name, label, "float", false, emptyList(), false, "", "", "", null, null)

    private fun secret(name: String, label: String): FieldMeta =
        FieldMeta(name, label, "secret", true, emptyList(), false, "", "", "", null, null)

    private fun enum(name: String, label: String, options: List<String>): FieldMeta =
        FieldMeta(name, label, "enum", false, options, false, "", "", "", null, null)

    private fun bool(name: String, label: String, default: Boolean): FieldMeta =
        FieldMeta(name, label, "bool", false, emptyList(), default, "", "", "", null, null)

    private fun fallbackLabel(key: String): String = when (key) {
        "site" -> "Site address"
        "sudo" -> "Sudo assurance levels"
        "links" -> "Footer links"
        "errors" -> "Error redirects"
        "smtp" -> "Mail (SMTP)"
        "ntfy" -> "Notifications (ntfy)"
        "oauth" -> "OAuth sign-in"
        "registration" -> "Registration"
        "webhooks" -> "Outbound URL policy"
        "experimental" -> "Experimental"
        "legacy" -> "Legacy compatibility"
        else -> key
    }

    private fun unit(path: String, payload: JSONObject, context: Context): Result<Unit> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.post(AdminApi.baseUrl(context), path, payload, credential)
        return if (response.isSuccess()) Result.Ok(Unit) else failure(response)
    }

    /** For the two test buttons: a green answer carries a human message. */
    private fun message(path: String, payload: JSONObject, context: Context): Result<String> {
        val credential = AdminApi.credential(context) ?: return Result.Unauthorized
        val response = AdminApi.post(AdminApi.baseUrl(context), path, payload, credential)
        if (!response.isSuccess()) return failure(response)
        return Result.Ok(response.body?.optString("message").orEmpty())
    }

    private fun AdminApi.HttpResult.isSuccess(): Boolean = status in 200..299

    private fun failure(response: AdminApi.HttpResult): Result<Nothing> = when (response.status) {
        HttpURLConnection.HTTP_UNAUTHORIZED -> Result.Unauthorized
        HttpURLConnection.HTTP_FORBIDDEN -> Result.Forbidden
        else -> Result.Failed(
            response.status,
            response.body?.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: response.body?.optString("error")?.takeIf { it.isNotBlank() }
        )
    }

    private val NTFY_FIELDS = listOf(
        Triple("id", "ID", "text"),
        Triple("label", "Name", "text"),
        Triple("enabled", "Enabled", "bool"),
        Triple("server", "Server", "text"),
        Triple("topic", "Topic", "text"),
        Triple("token", "Access token", "secret"),
        Triple("click", "Click-through URL", "text"),
        Triple("timeout", "Timeout (seconds)", "float"),
        Triple("levels", "Levels", "array")
    )

    private val OAUTH_FIELDS = listOf(
        Triple("id", "ID", "text"),
        Triple("label", "Display name", "text"),
        Triple("client_id", "Client ID", "text"),
        Triple("client_secret", "Client secret", "secret"),
        Triple("scope", "Scope", "text"),
        Triple("authorize", "Authorize endpoint", "text"),
        Triple("token", "Token endpoint", "text"),
        Triple("userinfo", "Userinfo endpoint", "text"),
        Triple("sudo_points", "Sudo points", "text")
    )
}
