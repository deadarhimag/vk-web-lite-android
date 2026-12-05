package com.example.vkweb.paginationfixture

import com.example.vkweb.offline.StorageCategory
import com.example.vkweb.owner.OwnerPayload
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OwnerStorageTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun healsBothNamesAndReusesVerifiedFiles() {
        val root = folder.root
        val store = OfflineStore.get(Context(root))
        val directory = File(root, "offline/owners")
        fun ownerFile(key: String) = File(directory, OfflineStore.sha1(key) + ".json")
        val idFile = ownerFile("id:-42")
        val pathFile = ownerFile("path:/club42")
        val posts = JSONArray((1..51).map { JSONObject().put("key", "-42_$it").put("text", "Пост $it") })
        val raw = JSONObject().put("key", "/club42").put("ownerId", -42)
            .put("header", JSONObject().put("id", 42).put("kind", "group").put("name", "Тест"))
            .put("wallSeen", true).put("hasMore", true).put("posts", posts)
        val snapshot = checkNotNull(OwnerPayload.fromJson(raw))

        val oldTime = 1_600_000_000_000L
        pathFile.writeText(snapshot.toJson(50).toString())
        assertTrue(pathFile.setLastModified(oldTime))
        val pathObstruction = File(pathFile.path + ".tmp")
        assertTrue(pathObstruction.mkdir())
        assertTrue(File(pathObstruction, "keep").createNewFile())

        // Временный файл заблокирован каталогом: DurableTextFile не может открыть его на запись.
        val obstruction = File(idFile.path + ".tmp")
        assertTrue(obstruction.mkdir())
        assertTrue(File(obstruction, "keep").createNewFile())
        store.saveOwner(snapshot)
        assertFalse(idFile.exists())
        assertTrue("cold reuse must refresh the existing path file's time", pathFile.lastModified() > oldTime)
        assertTrue(pathObstruction.deleteRecursively())
        assertTrue(obstruction.deleteRecursively())
        store.saveOwner(snapshot)
        assertTrue("identical snapshot must retry the failed id write", idFile.isFile)
        assertEquals(pathFile.readText(), idFile.readText())

        assertTrue(pathFile.delete())
        store.saveOwner(snapshot)
        assertTrue("deduplication must restore the missing path alias", pathFile.isFile)

        val before = pathFile.readText()
        assertTrue(pathFile.setLastModified(oldTime))
        assertTrue(idFile.setLastModified(oldTime))
        File(pathFile.path + ".tmp").let {
            assertTrue(it.mkdir())
            assertTrue(File(it, "keep").createNewFile())
        }
        // Первые 50 записей и сохраняемые поля совпадают, меняется только 51-я запись.
        val tail = snapshot.posts.mapIndexed { i, post -> if (i == 50) post.copy(text = "Новый хвост") else post }
        store.saveOwner(snapshot.copy(posts = tail))
        assertEquals(before, pathFile.readText())
        assertEquals(50, JSONObject(before).getJSONArray("posts").length())
        assertTrue("reuse must refresh the existing path file's time", pathFile.lastModified() > oldTime)
        assertTrue(idFile.lastModified() > oldTime)

        var cleared = false
        store.clear(StorageCategory.PAGES) { cleared = true }
        assertTrue(cleared)
        assertFalse(idFile.exists())
        assertFalse(pathFile.exists())
        store.saveOwner(snapshot)
        assertEquals(before, idFile.readText())
        assertEquals(before, pathFile.readText())
    }
}
