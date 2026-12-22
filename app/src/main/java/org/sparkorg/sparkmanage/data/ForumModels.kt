package org.sparkorg.sparkmanage.data

import androidx.core.text.HtmlCompat
import java.text.SimpleDateFormat
import java.util.Locale

/** One row on the forum discussion list. */
internal data class ForumDiscussion(
    val id: String,
    val title: String,
    val authorName: String,
    val authorAvatar: String?,
    val createdAt: String,
    val lastPostedAt: String,
    val commentCount: Int,
    val tags: List<ForumTag>,
    val excerpt: String,
    val canReply: Boolean,
    val isSticky: Boolean,
    val isLocked: Boolean,
    val canSticky: Boolean = false,
    val canLock: Boolean = false,
    val canHide: Boolean = false,
    val canDelete: Boolean = false,
    val isHidden: Boolean = false,
    /** Byōbu private discussion (visible to moderators when flagged). */
    val isPrivateDiscussion: Boolean = false
) {
    /** Flarum's commentCount includes the first post. */
    val replyCount: Int get() = (commentCount - 1).coerceAtLeast(0)
}

/** One post inside a discussion, including Flarum's system/event posts. */
internal data class ForumPost(
    val id: String,
    val number: Int,
    val authorName: String,
    val authorAvatar: String?,
    val createdAt: String,
    val editedAt: String?,
    val contentType: String,
    val contentHtml: String,
    val eventTitle: String?,
    val isHidden: Boolean = false,
    val canHide: Boolean = false,
    val canEdit: Boolean = false,
    val canDelete: Boolean = false
) {
    val isComment: Boolean get() = contentType == "comment"
}

/**
 * A Flarum tag.
 *
 * Flarum does not expose an `isPrimary` flag in the tags payload; primary tags
 * (the ones shown in the forum navigation) are exactly the tags with a
 * non-null `position`, while secondary tags have `position: null`.
 */
internal data class ForumTag(
    val id: String,
    val name: String,
    val slug: String,
    val description: String,
    val color: String,
    val discussionCount: Int,
    val position: Int?
) {
    val isPrimary: Boolean get() = position != null
}

/** The signed-in forum user, as returned by `/api/users/{id}`. */
internal data class ForumUser(
    val id: String,
    val username: String,
    val displayName: String,
    val avatarUrl: String?,
    val groups: List<ForumGroup> = emptyList(),
    val suspendedUntil: String? = null,
    val canSuspend: Boolean = false,
    val canEdit: Boolean = false,
    val canEditGroups: Boolean = false,
    val canDelete: Boolean = false
) {
    val label: String
        get() = displayName.ifBlank { username }

    val suspended: Boolean get() = !suspendedUntil.isNullOrBlank()
}

/** One Flarum group, used by the user-group picker. */
internal data class ForumGroup(
    val id: String,
    val name: String
)

/**
 * One entry from Flarum's flag queue (`/api/flags`).
 *
 * The flag itself only carries a reason and a reference to the reported post;
 * the post → discussion → author chain is resolved from `included`.
 */
internal data class ForumFlag(
    val id: String,
    val reason: String,
    val reasonDetail: String?,
    val createdAt: String,
    val postId: String?,
    val discussionId: String?,
    val discussionTitle: String,
    val authorName: String,
    val authorAvatar: String?,
    val postExcerpt: String,
    val isPrivateDiscussion: Boolean
)

/** One JSON:API page plus the absolute URL of the next page, if any. */
internal data class ForumPage<T>(
    val items: List<T>,
    val nextUrl: String?
)

/**
 * A failed forum request.
 *
 * [status] is:
 *  - a positive HTTP status for a rejected request;
 *  - 0 for a network/parse failure;
 *  - -1 for a local failure (the encrypted token store is unavailable).
 *
 * [detail] carries a Flarum validation message when the server supplied one;
 * it never contains the submitted password or token.
 */
internal class ForumException(
    val status: Int,
    val detail: String? = null
) : Exception(detail ?: "forum request failed (status=$status)") {

    companion object {
        /** The encrypted token store could not persist a new token. */
        const val LOCAL_FAILURE = -1
    }
}

/** Formats Flarum's ISO-8601 timestamps without requiring API 26 java.time. */
internal object ForumTime {

    fun format(iso: String?): String {
        if (iso.isNullOrBlank()) return ""
        val cleaned = iso
            .replace(Regex("\\.\\d+"), "")
            .replace(Regex("Z$"), "+0000")
            .replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
        return try {
            val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
            val date = parser.parse(cleaned) ?: return iso
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(date)
        } catch (e: Exception) {
            iso
        }
    }
}

/** Converts Flarum's rendered HTML into a short plain-text excerpt. */
internal fun forumPlainText(html: String?): String {
    if (html.isNullOrBlank()) return ""
    val text = HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
    return text.replace(Regex("\\s+"), " ").trim()
}
