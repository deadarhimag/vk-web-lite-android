package com.example.vkweb.owner

import com.example.vkweb.video.VideoCatalog
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContentPaginationPayloadTest {
    @Test fun liveWallKeepsOwnerOrderAndDeduplicates() {
        val posts = JSONArray()
        for (id in 1..1010) {
            val post = JSONObject().put("key", "-42_$id")
            posts.put(post)
            if (id == 300) posts.put(post).put(JSONObject().put("key", "-43_300"))
        }
        val payload = JSONObject().put("key", "/club42").put("ownerId", -42)
            .put("postsMode", "replace").put("posts", posts).put("hasMore", true).put("wallSeen", true)
        val wall = OwnerPayload.fromJson(payload)!!
        assertEquals((1..1010).map { "-42_$it" }, wall.posts.map { it.key })
        assertNull(OwnerPayload.fromJson(payload.put("ownerId", -43)))
    }

    @Test fun videoCatalogRetainsEntriesBeyond300() {
        val items = JSONArray()
        for (id in 1..310) items.put(JSONObject().put("id", "-42_$id").put("title", "Видео"))
        val catalog = VideoCatalog.fromJson(JSONObject().put("key", "/").put("hasMore", true).put("items", items))!!
        assertEquals((1..310).map { "-42_$it" }, catalog.items.map { it.id })
    }
}
