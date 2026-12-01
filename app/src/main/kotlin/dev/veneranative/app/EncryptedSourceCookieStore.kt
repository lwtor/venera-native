package dev.veneranative.app

import dev.veneranative.core.model.SourceId
import dev.veneranative.data.source.SourcePrivateSettingsStore
import dev.veneranative.source.network.SourceCookieStore

/**
 * Persists each source's cookie snapshot through the source private settings store.
 *
 * Cookies are credentials for cookie-based logins, so they use the same Keystore-backed encryption
 * as source settings and login credentials instead of plain preferences.
 */
class EncryptedSourceCookieStore(
    private val settings: SourcePrivateSettingsStore,
) : SourceCookieStore {
    override fun read(sourceId: SourceId): String? = settings.readCookieJar(sourceId)

    override fun write(sourceId: SourceId, payload: String) {
        settings.writeCookieJar(sourceId, payload)
    }

    override fun clear(sourceId: SourceId) {
        settings.clearCookieJar(sourceId)
    }
}
