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
