package dev.veneranative.source.network

import dev.veneranative.core.model.SourceId
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-source cookie isolation is a hard product requirement (`AGENTS.md` 第 6 节), and the in-memory
 * jar has no Android dependency, so it is asserted on the JVM instead of only on a device.
 */
class PerSourceCookieJarRegistryTest {

    private val url: HttpUrl = "https://example.com/chapter/1".toHttpUrl()

    @Test
    fun `the same source always resolves to the same jar`() {
        val registry = PerSourceCookieJarRegistry()
        val sourceId = SourceId("source-a")

        assertSame(registry.forSource(sourceId), registry.forSource(sourceId))
    }

    @Test
    fun `cookies are isolated per source`() {
        val registry = PerSourceCookieJarRegistry()
        val first = registry.forSource(SourceId("source-a"))
        val second = registry.forSource(SourceId("source-b"))

        first.saveFromResponse(url, listOf(cookie(name = "session", value = "a")))

        assertEquals(1, first.loadForRequest(url).size)
        assertTrue(second.loadForRequest(url).isEmpty())
    }

    @Test
    fun `clearing a source drops only that source cookies`() {
        val registry = PerSourceCookieJarRegistry()
        val first = registry.forSource(SourceId("source-a"))
        val second = registry.forSource(SourceId("source-b"))
        first.saveFromResponse(url, listOf(cookie(name = "session", value = "a")))
        second.saveFromResponse(url, listOf(cookie(name = "session", value = "b")))

        registry.clear(SourceId("source-a"))

        assertTrue(registry.forSource(SourceId("source-a")).loadForRequest(url).isEmpty())
        assertEquals(1, registry.forSource(SourceId("source-b")).loadForRequest(url).size)
    }

    @Test
    fun `expired cookies are dropped on write and never returned`() {
        val registry = PerSourceCookieJarRegistry()
        val jar = registry.forSource(SourceId("source-a"))
        val expired = System.currentTimeMillis() - 1_000

        jar.saveFromResponse(url, listOf(cookie(name = "stale", value = "x", expiresAt = expired)))

        assertTrue(jar.loadForRequest(url).isEmpty())
    }

    @Test
    fun `cookies for another host are not returned`() {
        val jar = PerSourceCookieJarRegistry().forSource(SourceId("source-a"))
        jar.saveFromResponse(url, listOf(cookie(name = "session", value = "a")))

        assertTrue(jar.loadForRequest("https://other.example.org/chapter/1".toHttpUrl()).isEmpty())
    }

    @Test
    fun `cookies are restored from the store by a later process`() {
        val store = FakeCookieStore()
        val sourceId = SourceId("source-a")
        PerSourceCookieJarRegistry(store).forSource(sourceId)
            .saveFromResponse(url, listOf(cookie(name = "session", value = "persisted")))

        val restored = PerSourceCookieJarRegistry(store).forSource(sourceId).loadForRequest(url)

        assertEquals("persisted", restored.single().value)
    }

    @Test
    fun `session cookies survive a restart with the store`() {
        val store = FakeCookieStore()
        val sourceId = SourceId("source-a")
        val session = Cookie.Builder().name("sid").value("one").domain("example.com").path("/").build()
        PerSourceCookieJarRegistry(store).forSource(sourceId).saveFromResponse(url, listOf(session))

        val restored = PerSourceCookieJarRegistry(store).forSource(sourceId).loadForRequest(url)

        assertEquals("one", restored.single().value)
        assertFalse(restored.single().persistent)
    }

    @Test
    fun `expired cookies in a snapshot are not restored`() {
        val store = FakeCookieStore()
        val sourceId = SourceId("source-a")
        store.write(
            sourceId,
            """{"cookies":[{"name":"stale","value":"x","domain":"example.com","path":"/",""" +
                """"expiresAt":500,"secure":false,"httpOnly":false,"persistent":true,"hostOnly":false}]}""",
        )

        val restored = PerSourceCookieJarRegistry(store, now = { 1_000 })
            .forSource(sourceId)
            .loadForRequest(url)

        assertTrue(restored.isEmpty())
    }

    @Test
    fun `clearing a source removes its persisted snapshot`() {
        val store = FakeCookieStore()
        val sourceId = SourceId("source-a")
        val registry = PerSourceCookieJarRegistry(store)
        registry.forSource(sourceId).saveFromResponse(url, listOf(cookie(name = "session", value = "a")))

        registry.clear(sourceId)

        assertNull(store.read(sourceId))
        assertTrue(PerSourceCookieJarRegistry(store).forSource(sourceId).loadForRequest(url).isEmpty())
    }

    @Test
    fun `deleting cookies for a url keeps other domains in the snapshot`() {
        val store = FakeCookieStore()
        val sourceId = SourceId("source-a")
        val registry = PerSourceCookieJarRegistry(store)
        val jar = registry.forSource(sourceId)
        jar.saveFromResponse(
            url,
            listOf(
                cookie(name = "session", value = "a"),
                cookie(name = "other", value = "b", domain = "other.example.org"),
            ),
        )

        registry.deleteForRequest(sourceId, url)

        assertEquals(
            listOf("other.example.org"),
            PerSourceCookieJarRegistry(store).forSource(sourceId)
                .loadForRequest("https://other.example.org/".toHttpUrl())
                .map { it.domain },
        )
    }

    private class FakeCookieStore : SourceCookieStore {
        private val payloads = mutableMapOf<SourceId, String>()
        @Synchronized override fun read(sourceId: SourceId): String? = payloads[sourceId]
        @Synchronized override fun write(sourceId: SourceId, payload: String) { payloads[sourceId] = payload }
        @Synchronized override fun clear(sourceId: SourceId) { payloads.remove(sourceId) }
    }

    private fun cookie(
        name: String,
        value: String,
        expiresAt: Long = Long.MAX_VALUE,
        domain: String = "example.com",
    ): Cookie = Cookie.Builder()
        .name(name)
        .value(value)
        .domain(domain)
        .path("/")
        .expiresAt(expiresAt)
        .build()
}
