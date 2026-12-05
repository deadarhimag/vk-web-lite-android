package com.example.vkweb.paginationfixture

import com.example.vkweb.owner.OwnerActions
import com.example.vkweb.owner.OwnerHeader
import com.example.vkweb.owner.OwnerPayload
import com.example.vkweb.owner.OwnerRow
import com.example.vkweb.owner.OwnerRefreshResult
import com.example.vkweb.owner.PostPhoto
import com.example.vkweb.owner.WallPost
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

private object Actions : OwnerActions {
    override fun openLink(target: String) {}
    override fun openPhoto(photo: PostPhoto, gallery: List<PostPhoto>) {}
    override fun share(post: WallPost) {}
    override fun like(post: WallPost) {}
    override fun openAvatar(url: String) {}
    override fun write(header: OwnerHeader) {}
}

private fun wire(range: IntRange, revision: String, mode: String = "append", more: Boolean = true,
                 path: String = "/club42", owner: Long = -42): JSONObject {
    val feed = path == "/feed"
    val postOwner = if (feed) -42 else owner
    return JSONObject().put("key", path).put("ownerId", owner)
        .put("wallSeen", true).put("hasMore", more).put("complete", !more)
        .put("wallRevision", revision).put("postsMode", mode)
        .put("header", if (feed) JSONObject.NULL else JSONObject().put("kind", if (owner > 0) "user" else "group")
            .put("id", kotlin.math.abs(owner)).put("name", "Тест"))
        .put("posts", JSONArray(range.map { id ->
            JSONObject().put("key", "${postOwner}_$id").put("url", "/wall${postOwner}_$id")
                .put("text", "Пост $id").put("photos", JSONArray().put(JSONObject()
                    .put("url", "https://example.org/photo.jpg").put("width", 640).put("height", 480)))
        }))
}

private fun decode(json: JSONObject) = checkNotNull(OwnerPayload.fromJson(json))
private fun numbers(panel: OwnerPanel) = panel.current!!.posts.map { it.key.substringAfter('_').toInt() }

private fun nativeDecode() {
    val parsed = decode(wire(1..1010, "test:1", "replace"))
    check(parsed.posts.size == 1010) { "native decode has ${parsed.posts.size}, expected 1010" }
    val legacy = wire(1..310, "", "replace").apply { remove("postsMode"); remove("wallRevision") }
    check(decode(legacy).posts.size == 310)
    println("PASS native decode: 1010 live and 310 saved")
}

private fun interface300() {
    val root = View()
    var requests = 0
    val panel = OwnerPanel(root, Actions, { requests++ })
    panel.show("/club42")
    panel.update(decode(wire(11..300, "test:29", "replace")))
    val update = OwnerRefreshResult.fromJson(JSONObject().put("operation", "1").put("key", "/club42")
        .put("payload", wire(1..10, "test:29", "prepend")))!!.payload!!
    panel.update(update)
    check(numbers(panel) == (1..300).toList())
    root.list.scrollToEnd()
    println("native has ${numbers(panel).size}, requests=$requests")
    check(requests == 1) { "no continuation requested at 300 posts" }
    panel.update(decode(wire(1..300, "test:29", "replace").put("snapshot", true)))
    panel.update(decode(wire(IntRange.EMPTY, "test:29")))
    check(requests == 1) { "snapshot or metadata acknowledged an outstanding request" }
    root.list.expireTimers()
    check(requests == 1) { "timeout retried automatically" }
    (root.list.adapter as OwnerAdapter).onRetry()
    check(requests == 2) { "footer cannot retry after timeout" }
    panel.update(decode(wire(301..310, "test:30", more = false)))
    check(numbers(panel) == (1..310).toList())
    check(panel.current!!.posts.last().photos.single().width == 640)
    root.list.scrollToEnd()
    check(requests == 2) { "requested beyond confirmed end" }
    panel.show("/id42")
    panel.update(decode(wire(311..320, "test:31")))
    check(panel.current == null) { "other owner route applied after navigation" }
    println("PASS native interface: 290 + ownerRefresh 10, retry, snapshot, end and cancellation")
}

private fun savedAndPaged() {
    for ((path, owner) in listOf("/club42" to -42L, "/id42" to 42L, "/feed" to 1_000_000_000_000_000L)) {
        val root = View()
        var requests = 0
        val panel = OwnerPanel(root, Actions, { requests++ })
        panel.show(path)
        panel.showSaved(decode(wire(1..330, "", "replace", path = path, owner = owner)).copy(key = path))
        for (start in 1..1010 step 10) {
            panel.update(decode(wire(start..start + 9, "test:$start", if (start == 1) "replace" else "append",
                more = start < 1001, path = path, owner = owner)))
            check(numbers(panel) == (1..maxOf(330, start + 9)).toList())
            if (start == 291 || start == 491 || start == 991) {
                val before = requests
                root.list.scrollToEnd()
                check(requests == before + 1) { "$path stopped at ${start + 9}" }
            }
        }
        check(!panel.current!!.hasMore)
        check(root.list.adapter!!.currentList.none { it is OwnerRow.Footer })
    }
    println("PASS native saved 330 and live 1010, exact order for community, profile and feed")
}

private fun cursorBeforeHead() {
    val root = View()
    val panel = OwnerPanel(root, Actions, {})
    panel.show("/club42")
    panel.showSaved(decode(wire(1..330, "", "replace")))
    val cursorPage = wire(11..300, "test:29", "replace").put("needsWallHead", true)
    panel.update(decode(cursorPage))
    panel.update(decode(wire(1..10, "test:29", "prepend")))
    panel.update(decode(wire(301..310, "test:30", more = false).put("complete", false)))
    check(!panel.current!!.hasMore)
    check(numbers(panel) == (1..330).toList()) { "refresh plus an unverified cursor chain cannot prune saved posts" }
}

private fun music(withSnapshots: Boolean) {
    val view = RecyclerView()
    val saved = (1..300).toList()
    var requests = 0
    val list = RefreshableList(view, ListAdapter<Int, Unit>(), { it }, "music") { requests++ }
    list.showSaved(saved)
    for (count in listOf(50, 100, 150, 200, 250, 300)) {
        val before = requests
        val fresh = (1..count).toList()
        check(list.refresh(fresh, hasMore = true, sameList = true, complete = false) == saved)
        view.scrollToEnd()
        check(requests == before + 1) { "stopped after $count fresh tracks with 300 saved, requests=$requests" }
        if (withSnapshots) {
            repeat(4) { list.refresh(fresh, hasMore = true, sameList = true, complete = false) }
            check(requests == before + 1) { "repeat snapshot requested another page" }
        }
    }
    list.clear()
    list.showSaved(saved)
    val before = requests
    list.refresh((1..50).toList(), hasMore = true, sameList = true, complete = false)
    view.scrollToEnd()
    check(requests == before + 1)
    println("PASS music: saved 300; 50 → 300 live; repeated snapshots and reopen")
}

class PaginationChecks {
    @Test fun nativeDecodeOver300() = nativeDecode()
    @Test fun continueAfter290Plus10() = interface300()
    @Test fun savedTailAndTerminalPage() = savedAndPaged()
    @Test fun retainsSavedPostsAfterCursorAndExplicitHead() = cursorBeforeHead()
    @Test fun musicWithSaved300() = music(withSnapshots = false)
    @Test fun musicIgnoresRepeatedSnapshots() = music(withSnapshots = true)
}
