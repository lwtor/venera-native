package dev.veneranative.source.network

import dev.veneranative.core.model.SourceId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * Durable storage for one source's cookie jar.
 *
 * The payload is opaque JSON produced by [PerSourceCookieJarRegistry]; implementations only have to
 * keep a string per source. Android stores it encrypted because session cookies are credentials.
 */
interface SourceCookieStore {
    fun read(sourceId: SourceId): String?
    fun write(sourceId: SourceId, payload: String)
    fun clear(sourceId: SourceId)

    /** Used by tests and by callers that only need an in-process jar. */
    data object None : SourceCookieStore {
        override fun read(sourceId: SourceId): String? = null
        override fun write(sourceId: SourceId, payload: String) = Unit
        override fun clear(sourceId: SourceId) = Unit
    }
}

/**
 * One OkHttp cookie jar per source.
 *
 * A source signs in through ordinary HTTP responses, so the session lives in the jar rather than in
 * the source script's `saveData`. Keeping that jar only in process memory logged every user out of
 * cookie-based sites after each restart; the optional [store] persists a snapshot and seeds the jar
 * again on first use.
 */
class PerSourceCookieJarRegistry(
    private val store: SourceCookieStore = SourceCookieStore.None,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val jars = ConcurrentHashMap<SourceId, PersistentCookieJar>()

    fun forSource(sourceId: SourceId): CookieJar = jarFor(sourceId)

    fun setForRequest(sourceId: SourceId, url: HttpUrl, cookies: List<Cookie>) {
        jarFor(sourceId).setCookies(url, cookies)
    }

    fun deleteForRequest(sourceId: SourceId, url: HttpUrl) {
        jarFor(sourceId).deleteCookies(url)
    }

    fun clear(sourceId: SourceId) {
        jars.remove(sourceId)?.clear()
        store.clear(sourceId)
    }

    private fun jarFor(sourceId: SourceId): PersistentCookieJar =
        jars.computeIfAbsent(sourceId) { PersistentCookieJar(sourceId, store, now) }
}

/**
 * In-memory jar with an optional write-through snapshot.
 *
 * Cookies are compared by name/domain/path, like the previous implementation. Expiry is only applied
 * to persistent cookies: a session cookie's `expiresAt` is OkHttp's year-9999 sentinel, not an
 * expiry the server declared.
 */
internal class PersistentCookieJar(
    private val sourceId: SourceId,
    private val store: SourceCookieStore,
    private val now: () -> Long,
) : CookieJar {
    private val cookies = LinkedHashMap<CookieKey, Cookie>()
    private var loaded = false
    private var cleared = false

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        update(url, cookies)
    }

    @Synchronized
    fun setCookies(url: HttpUrl, cookies: List<Cookie>) {
        update(url, cookies)
    }

    @Synchronized
    fun deleteCookies(url: HttpUrl) {
        if (cleared) return
        ensureLoaded()
        removeExpired(now())
        val previousSize = cookies.size
        cookies.entries.removeAll { (_, cookie) -> cookie.matches(url) }
        if (cookies.size != previousSize) persist()
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (cleared) return emptyList()
        ensureLoaded()
        removeExpired(now())
        return cookies.values.filter { cookie -> cookie.matches(url) }
    }

    @Synchronized
    fun clear() {
        cleared = true
        loaded = true
        cookies.clear()
    }

    private fun update(url: HttpUrl, incoming: List<Cookie>) {
        if (cleared) return
        ensureLoaded()
        val current = now()
        removeExpired(current)
        incoming.forEach { cookie ->
            val key = cookie.key()
            if (cookie.isExpired(current)) {
                cookies.remove(key)
            } else {
                cookies[key] = cookie
            }
        }
        persist()
    }

    private fun ensureLoaded() {
        if (loaded || cleared) return
        loaded = true
        val payload = runCatching { store.read(sourceId) }.getOrNull() ?: return
        val current = now()
        runCatching {
            Json.parseToJsonElement(payload).jsonObject["cookies"]?.jsonArray
        }.getOrNull()?.forEach { element ->
            val cookie = runCatching { decodeCookie(element.jsonObject) }.getOrNull() ?: return@forEach
            if (!cookie.isExpired(current)) cookies[cookie.key()] = cookie
        }
    }

    private fun removeExpired(current: Long) {
        cookies.entries.removeAll { (_, cookie) -> cookie.isExpired(current) }
    }

    private fun persist() {
        if (cleared) return
        val payload = buildJsonObject {
            put(
                "cookies",
                JsonArray(
                    cookies.values.map { cookie ->
                        buildJsonObject {
                            put("name", JsonPrimitive(cookie.name))
                            put("value", JsonPrimitive(cookie.value))
                            put("domain", JsonPrimitive(cookie.domain))
                            put("path", JsonPrimitive(cookie.path))
                            put("expiresAt", JsonPrimitive(cookie.expiresAt))
                            put("secure", JsonPrimitive(cookie.secure))
                            put("httpOnly", JsonPrimitive(cookie.httpOnly))
                            put("persistent", JsonPrimitive(cookie.persistent))
                            put("hostOnly", JsonPrimitive(cookie.hostOnly))
                            cookie.sameSite?.let { put("sameSite", JsonPrimitive(it)) }
                        }
                    },
                ),
            )
        }.toString()
        // Losing a snapshot must not fail the response that carried the cookie; the jar itself
        // still has the session until this process ends.
        runCatching { store.write(sourceId, payload) }
    }

    private fun decodeCookie(value: JsonObject): Cookie {
        val name = value["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val cookieValue = value["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val domain = value["domain"]?.jsonPrimitive?.contentOrNull.orEmpty()
        require(name.isNotBlank() && domain.isNotBlank())
        val path = value["path"]?.jsonPrimitive?.contentOrNull ?: "/"
        val persistent = value["persistent"]?.jsonPrimitive?.booleanOrNull ?: false
        val hostOnly = value["hostOnly"]?.jsonPrimitive?.booleanOrNull ?: true
        return Cookie.Builder()
            .name(name)
            .value(cookieValue)
            .path(path)
            .apply {
                if (hostOnly) hostOnlyDomain(domain) else domain(domain)
                if (persistent) expiresAt(value["expiresAt"]?.jsonPrimitive?.longOrNull ?: Long.MAX_VALUE)
                if (value["secure"]?.jsonPrimitive?.booleanOrNull == true) secure()
                if (value["httpOnly"]?.jsonPrimitive?.booleanOrNull == true) httpOnly()
                value["sameSite"]?.jsonPrimitive?.contentOrNull?.let { sameSite(it) }
            }
            .build()
    }

    private fun Cookie.key() = CookieKey(name, domain, path)

    private fun Cookie.isExpired(current: Long) = persistent && expiresAt <= current

    private data class CookieKey(
        val name: String,
        val domain: String,
        val path: String,
    )
}
