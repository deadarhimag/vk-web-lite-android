package com.example.vkweb.owner

import com.example.vkweb.offline.ListMerge

/** Порядок записей, полученных от страницы. Хвост сохранённого списка остаётся видимым, пока страница до него не дошла. */
internal class OwnerWall {
    private val live = LinkedHashMap<String, WallPost>()
    var revision = ""
        private set
    var hasMore = false
        private set
    val hasLiveWall: Boolean get() = revision.isNotEmpty()
    val size: Int get() = live.size

    fun contains(key: String) = live.containsKey(key)

    fun updateKnown(post: WallPost) {
        if (post.key in live) live[post.key] = post
    }

    fun merge(shown: List<WallPost>, fresh: OwnerPayload): List<WallPost> {
        if (!fresh.wallSeen || fresh.wallRevision.isEmpty()) return shown
        val newRevision = fresh.wallRevision != revision
        if (newRevision) {
            revision = fresh.wallRevision
            hasMore = fresh.hasMore
        }
        if (!newRevision && fresh.posts.isEmpty()) return shown
        // Подпись адреса картинки может меняться без изменения самой записи.
        val allShownAreLive = shown.size == live.size
        val known = if (allShownAreLive) live else shown.associateBy { it.key }
        val incoming = fresh.posts.map { PostMerge.stabilize(known[it.key], it) }
        when (fresh.postsMode) {
            OwnerPostsMode.APPEND -> incoming.forEach { live[it.key] = it }
            OwnerPostsMode.REPLACE -> {
                live.clear()
                incoming.forEach { live[it.key] = it }
            }
            OwnerPostsMode.PREPEND -> {
                val ordered = ListMerge.freshFirst(live.values.toList(), incoming) { it.key }
                live.clear()
                ordered.forEach { live[it.key] = it }
            }
        }
        val loaded = live.values.toList()
        return when {
            fresh.needsWallHead -> ListMerge.stable(shown, loaded) { it.key }
            fresh.complete || (allShownAreLive && fresh.postsMode != OwnerPostsMode.REPLACE) -> loaded
            else -> ListMerge.freshFirst(shown, loaded) { it.key }
        }
    }

    fun clear() {
        live.clear()
        revision = ""
        hasMore = false
    }
}
