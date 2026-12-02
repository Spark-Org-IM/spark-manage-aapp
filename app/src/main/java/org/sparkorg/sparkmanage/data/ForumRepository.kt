package org.sparkorg.sparkmanage.data

import android.content.Context

/**
 * Forum operations used by the UI.
 *
 * Public reads transparently retry without a token when Flarum rejects a
 * stale token with 401, so browsing keeps working after a session expires.
 * Writes clear the expired token and let the caller ask the user to sign in
 * again.
 *
 * Every method is blocking and must run on a background thread.
 */
internal object ForumRepository {

    fun base(context: Context): String =
        InstanceConfigRepository.effectiveForum(context)

    fun isSignedIn(context: Context): Boolean =
        ForumSessionStore.token(context) != null

    fun displayName(context: Context): String =
        ForumSessionStore.displayName(context)

    fun discussions(
        context: Context,
        query: String,
        tagSlug: String?
    ): ForumPage<ForumDiscussion> = read(context) { token ->
        ForumApi.discussions(base(context), token, query, tagSlug)
    }

    fun discussionsPage(
        context: Context,
        url: String
    ): ForumPage<ForumDiscussion> = read(context) { token ->
        ForumApi.discussionsPage(base(context), token, url)
    }

    fun discussion(context: Context, id: String): ForumDiscussion = read(context) { token ->
        ForumApi.discussion(base(context), token, id)
    }

    fun posts(context: Context, discussionId: String): ForumPage<ForumPost> =
        read(context) { token ->
            ForumApi.posts(base(context), token, discussionId)
        }

    fun postsPage(context: Context, url: String): ForumPage<ForumPost> =
        read(context) { token ->
            ForumApi.postsPage(base(context), token, url)
        }

    fun tags(context: Context): List<ForumTag> = read(context) { token ->
        ForumApi.tags(base(context), token)
    }

    /**
     * Exchanges forum credentials for a Flarum token.
     *
     * The password is passed through to the HTTPS request and is not stored.
     * The display name is fetched once so the forum screen can show who is
     * signed in; if that extra request fails the login still succeeds.
     */
    fun login(context: Context, identification: String, password: String): ForumUser {
        val forumBase = base(context)
        val login = ForumApi.login(forumBase, identification.trim(), password)
        val user = login.userId?.let { userId ->
            runCatching { ForumApi.user(forumBase, login.token, userId) }.getOrNull()
        }
        val fallbackName = identification.trim().takeUnless { it.contains('@') }.orEmpty()
        val label = user?.label.orEmpty().ifBlank { fallbackName }
        val stored = ForumSessionStore.save(
            context,
            login.token,
            login.userId,
            label,
            forumBase
        )
        if (!stored) throw ForumException(ForumException.LOCAL_FAILURE, null)
        return user ?: ForumUser(
            id = login.userId.orEmpty(),
            username = fallbackName,
            displayName = label,
            avatarUrl = null
        )
    }

    fun logout(context: Context) {
        ForumSessionStore.clear(context)
    }

    fun createDiscussion(
        context: Context,
        title: String,
        content: String,
        tagIds: List<String>
    ): String = write(context) { token ->
        ForumApi.createDiscussion(
            base(context),
            token,
            title.trim(),
            content.trim(),
            tagIds
        )
    }

    fun reply(context: Context, discussionId: String, content: String): String =
        write(context) { token ->
            ForumApi.createPost(
                base(context),
                token,
                discussionId,
                content.trim()
            )
        }

    // ── moderation ────────────────────────────────────────────────────────

    fun setSticky(context: Context, discussionId: String, value: Boolean) {
        write(context) { token ->
            ForumApi.setSticky(base(context), token, discussionId, value)
        }
    }

    fun setLocked(context: Context, discussionId: String, value: Boolean) {
        write(context) { token ->
            ForumApi.setLocked(base(context), token, discussionId, value)
        }
    }

    fun setHidden(context: Context, discussionId: String, value: Boolean) {
        write(context) { token ->
            ForumApi.setHidden(base(context), token, discussionId, value)
        }
    }

    fun deleteDiscussion(context: Context, discussionId: String) {
        write(context) { token ->
            ForumApi.deleteDiscussion(base(context), token, discussionId)
        }
    }

    fun flags(context: Context): ForumPage<ForumFlag> = write(context) { token ->
        ForumApi.flags(base(context), token, 0)
    }

    fun flagsPage(context: Context, url: String): ForumPage<ForumFlag> =
        write(context) { token ->
            ForumApi.flagsPage(base(context), token, url)
        }

    fun dismissFlag(context: Context, postId: String) {
        write(context) { token ->
            ForumApi.dismissFlag(base(context), token, postId)
        }
    }

    fun hidePost(context: Context, postId: String, hidden: Boolean = true) {
        write(context) { token ->
            ForumApi.hidePost(base(context), token, postId, hidden)
        }
    }

    fun editPost(context: Context, postId: String, content: String) {
        write(context) { token ->
            ForumApi.editPost(base(context), token, postId, content)
        }
    }

    fun deletePost(context: Context, postId: String) {
        write(context) { token ->
            ForumApi.deletePost(base(context), token, postId)
        }
    }

    fun post(context: Context, postId: String): ForumPost = read(context) { token ->
        ForumApi.post(base(context), token, postId)
    }

    /* ── forum users ─────────────────────────────────────────────────────── */

    fun users(context: Context, query: String): ForumPage<ForumUser> =
        write(context) { token ->
            ForumApi.users(base(context), token, query, 0)
        }

    fun usersPage(context: Context, url: String): ForumPage<ForumUser> =
        write(context) { token ->
            ForumApi.usersPage(base(context), token, url)
        }

    fun groups(context: Context): List<ForumGroup> = write(context) { token ->
        ForumApi.groups(base(context), token)
    }

    /**
     * Suspends a forum account. [days] null means "permanent", represented as
     * a suspension far in the future because Flarum has no permanent flag.
     */
    fun suspend(context: Context, userId: String, days: Int?, reason: String) {
        val calendar = java.util.Calendar.getInstance()
        if (days == null) {
            calendar.add(java.util.Calendar.YEAR, 100)
        } else {
            calendar.add(java.util.Calendar.DAY_OF_YEAR, days)
        }
        val format = java.text.SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            java.util.Locale.US
        ).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        write(context) { token ->
            ForumApi.suspendUser(
                base(context),
                token,
                userId,
                format.format(calendar.time),
                reason
            )
        }
    }

    fun unsuspend(context: Context, userId: String) {
        write(context) { token ->
            ForumApi.unsuspendUser(base(context), token, userId)
        }
    }

    fun editUser(
        context: Context,
        userId: String,
        displayName: String?,
        email: String?
    ) {
        write(context) { token ->
            ForumApi.editUser(base(context), token, userId, displayName, email)
        }
    }

    fun setUserGroups(context: Context, userId: String, groupIds: List<String>) {
        write(context) { token ->
            ForumApi.setUserGroups(base(context), token, userId, groupIds)
        }
    }

    fun deleteUser(context: Context, userId: String) {
        write(context) { token ->
            ForumApi.deleteUser(base(context), token, userId)
        }
    }

    /** Runs a read; a stale token is dropped and the request retried anonymously. */
    private fun <T> read(context: Context, block: (String?) -> T): T {
        val token = ForumSessionStore.token(context)
        return try {
            block(token)
        } catch (e: ForumException) {
            if (e.status == 401 && token != null) {
                ForumSessionStore.clear(context)
                block(null)
            } else {
                throw e
            }
        }
    }

    private fun <T> write(context: Context, block: (String) -> T): T {
        val token = ForumSessionStore.token(context)
            ?: throw ForumException(401, null)
        return try {
            block(token)
        } catch (e: ForumException) {
            if (e.status == 401) ForumSessionStore.clear(context)
            throw e
        }
    }
}
