package dev.veneranative.data.source

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.veneranative.core.model.SourceId
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.json.JSONObject

/** Encrypted persistence for per-source setting overrides. Values are JSON primitives. */
interface SourcePrivateSettingsStore {
    fun read(sourceId: SourceId): Map<String, String>
    fun write(sourceId: SourceId, values: Map<String, String>)
    fun readSourceData(sourceId: SourceId): String = "{}"
    fun writeSourceData(sourceId: SourceId, dataJson: String) = Unit
    fun readLoginCredentials(sourceId: SourceId): Pair<String, String>? = null
    fun writeLoginCredentials(sourceId: SourceId, account: String, password: String) = Unit
    fun clearLoginCredentials(sourceId: SourceId) = Unit
    fun readCookieJar(sourceId: SourceId): String? = null
    fun writeCookieJar(sourceId: SourceId, payload: String) = Unit
    fun clearCookieJar(sourceId: SourceId) = Unit
    fun clear(sourceId: SourceId)
}

class InMemorySourcePrivateSettingsStore : SourcePrivateSettingsStore {
    private val values = mutableMapOf<SourceId, Map<String, String>>()
    private val data = mutableMapOf<SourceId, String>()
    private val credentials = mutableMapOf<SourceId, Pair<String, String>>()
    private val cookieJars = mutableMapOf<SourceId, String>()
    @Synchronized override fun read(sourceId: SourceId) = values[sourceId].orEmpty()
    @Synchronized override fun write(sourceId: SourceId, values: Map<String, String>) { this.values[sourceId] = values.toMap() }
    @Synchronized override fun readSourceData(sourceId: SourceId) = data[sourceId] ?: "{}"
    @Synchronized override fun writeSourceData(sourceId: SourceId, dataJson: String) { data[sourceId] = dataJson }
    @Synchronized override fun readLoginCredentials(sourceId: SourceId) = credentials[sourceId]
    @Synchronized override fun writeLoginCredentials(sourceId: SourceId, account: String, password: String) {
        credentials[sourceId] = account to password
    }
    @Synchronized override fun clearLoginCredentials(sourceId: SourceId) { credentials.remove(sourceId) }
    @Synchronized override fun readCookieJar(sourceId: SourceId) = cookieJars[sourceId]
    @Synchronized override fun writeCookieJar(sourceId: SourceId, payload: String) { cookieJars[sourceId] = payload }
    @Synchronized override fun clearCookieJar(sourceId: SourceId) { cookieJars.remove(sourceId) }
    @Synchronized override fun clear(sourceId: SourceId) {
        values.remove(sourceId); data.remove(sourceId); credentials.remove(sourceId); cookieJars.remove(sourceId)
    }
}

class AndroidSourcePrivateSettingsStore(context: Context) : SourcePrivateSettingsStore {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    @Synchronized
    override fun read(sourceId: SourceId): Map<String, String> {
        val key = preferenceKey(sourceId)
        val encoded = preferences.getString(key, null) ?: return emptyMap()
        return runCatching {
            val blob = Base64.decode(encoded, Base64.NO_WRAP)
            require(blob.size > NONCE_BYTES)
            val nonce = blob.copyOfRange(0, NONCE_BYTES)
            val ciphertext = blob.copyOfRange(NONCE_BYTES, blob.size)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, loadOrCreateKey(), GCMParameterSpec(TAG_BITS, nonce))
                updateAAD(aad(sourceId))
            }
            val json = JSONObject(String(cipher.doFinal(ciphertext), Charsets.UTF_8))
            buildMap {
                val names = json.keys()
                while (names.hasNext()) {
                    val name = names.next()
                    if (SETTING_KEY.matches(name)) put(name, json.get(name).toString())
                }
            }
        }.getOrElse {
            clear(sourceId)
            emptyMap()
        }
    }

    @Synchronized
    override fun write(sourceId: SourceId, values: Map<String, String>) {
        require(values.keys.all(SETTING_KEY::matches))
        val json = JSONObject()
        values.forEach { (key, value) ->
            val parsed = org.json.JSONTokener(value).nextValue()
            require(parsed == JSONObject.NULL || parsed is String || parsed is Number || parsed is Boolean) {
                "Only JSON primitive setting values can be stored."
            }
            json.put(key, parsed)
        }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, loadOrCreateKey())
            updateAAD(aad(sourceId))
        }
        val nonce = cipher.iv
        val encrypted = cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        val blob = ByteArray(nonce.size + encrypted.size)
        nonce.copyInto(blob)
        encrypted.copyInto(blob, nonce.size)
        check(preferences.edit().putString(preferenceKey(sourceId), Base64.encodeToString(blob, Base64.NO_WRAP)).commit()) {
            "Could not save source settings."
        }
    }

    @Synchronized
    override fun readSourceData(sourceId: SourceId): String {
        val encoded = preferences.getString(dataPreferenceKey(sourceId), null) ?: return "{}"
        return runCatching {
            val blob = Base64.decode(encoded, Base64.NO_WRAP)
            require(blob.size > NONCE_BYTES)
            val nonce = blob.copyOfRange(0, NONCE_BYTES)
            val ciphertext = blob.copyOfRange(NONCE_BYTES, blob.size)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, loadOrCreateKey(), GCMParameterSpec(TAG_BITS, nonce))
                updateAAD(aad(sourceId, "data"))
            }
            sanitizeSourceData(String(cipher.doFinal(ciphertext), Charsets.UTF_8))
        }.getOrElse {
            clearSourceData(sourceId)
            "{}"
        }
    }

    @Synchronized
    override fun writeSourceData(sourceId: SourceId, dataJson: String) {
        val sanitized = sanitizeSourceData(dataJson)
        val plain = sanitized.toByteArray(Charsets.UTF_8)
        require(plain.size <= MAX_SOURCE_DATA_BYTES) { "Source session data exceeded the allowed size." }
        if (readSourceData(sourceId) == sanitized) return
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, loadOrCreateKey())
            updateAAD(aad(sourceId, "data"))
        }
        val encrypted = cipher.doFinal(plain)
        val blob = ByteArray(cipher.iv.size + encrypted.size)
        cipher.iv.copyInto(blob)
        encrypted.copyInto(blob, cipher.iv.size)
        check(preferences.edit().putString(dataPreferenceKey(sourceId), Base64.encodeToString(blob, Base64.NO_WRAP)).commit()) {
            "Could not save source session data."
        }
    }

    @Synchronized
    override fun readLoginCredentials(sourceId: SourceId): Pair<String, String>? {
        val encoded = preferences.getString(credentialsPreferenceKey(sourceId), null) ?: return null
        return runCatching {
            val blob = Base64.decode(encoded, Base64.NO_WRAP)
            require(blob.size > NONCE_BYTES)
            val nonce = blob.copyOfRange(0, NONCE_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, loadOrCreateKey(), GCMParameterSpec(TAG_BITS, nonce))
                updateAAD(aad(sourceId, "login-credentials"))
            }
            val json = JSONObject(String(cipher.doFinal(blob.copyOfRange(NONCE_BYTES, blob.size)), Charsets.UTF_8))
            val account = json.optString("account").takeIf(String::isNotBlank) ?: return@runCatching null
            val password = json.optString("password").takeIf(String::isNotBlank) ?: return@runCatching null
            account to password
        }.getOrElse {
            clearLoginCredentials(sourceId)
            null
        }
    }

    @Synchronized
    override fun writeLoginCredentials(sourceId: SourceId, account: String, password: String) {
        require(account.isNotBlank() && password.isNotBlank())
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, loadOrCreateKey())
            updateAAD(aad(sourceId, "login-credentials"))
        }
        val json = JSONObject().put("account", account).put("password", password).toString()
        val encrypted = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        val blob = ByteArray(cipher.iv.size + encrypted.size)
        cipher.iv.copyInto(blob)
        encrypted.copyInto(blob, cipher.iv.size)
        check(preferences.edit().putString(credentialsPreferenceKey(sourceId), Base64.encodeToString(blob, Base64.NO_WRAP)).commit()) {
            "Could not save encrypted source login credentials."
        }
    }

    @SuppressLint("ApplySharedPref")
    @Synchronized
    override fun clearLoginCredentials(sourceId: SourceId) {
        check(preferences.edit().remove(credentialsPreferenceKey(sourceId)).commit()) { "Could not clear source login credentials." }
    }

    @Synchronized
    override fun readCookieJar(sourceId: SourceId): String? {
        val encoded = preferences.getString(cookieJarPreferenceKey(sourceId), null) ?: return null
        return runCatching {
            val blob = Base64.decode(encoded, Base64.NO_WRAP)
            require(blob.size > NONCE_BYTES)
            val nonce = blob.copyOfRange(0, NONCE_BYTES)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, loadOrCreateKey(), GCMParameterSpec(TAG_BITS, nonce))
                updateAAD(aad(sourceId, "cookies"))
            }
            val plain = cipher.doFinal(blob.copyOfRange(NONCE_BYTES, blob.size))
            require(plain.size <= MAX_COOKIE_JAR_BYTES)
            String(plain, Charsets.UTF_8)
        }.getOrElse {
            clearCookieJar(sourceId)
            null
        }
    }

    @Synchronized
    override fun writeCookieJar(sourceId: SourceId, payload: String) {
        val plain = payload.toByteArray(Charsets.UTF_8)
        require(plain.size <= MAX_COOKIE_JAR_BYTES) { "Source cookie jar exceeded the allowed size." }
        if (readCookieJar(sourceId) == payload) return
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, loadOrCreateKey())
            updateAAD(aad(sourceId, "cookies"))
        }
        val encrypted = cipher.doFinal(plain)
        val blob = ByteArray(cipher.iv.size + encrypted.size)
        cipher.iv.copyInto(blob)
        encrypted.copyInto(blob, cipher.iv.size)
        check(preferences.edit().putString(cookieJarPreferenceKey(sourceId), Base64.encodeToString(blob, Base64.NO_WRAP)).commit()) {
            "Could not save source cookies."
        }
    }

    @SuppressLint("ApplySharedPref")
    @Synchronized
    override fun clearCookieJar(sourceId: SourceId) {
        check(preferences.edit().remove(cookieJarPreferenceKey(sourceId)).commit()) { "Could not clear source cookies." }
    }

    @SuppressLint("ApplySharedPref")
    @Synchronized
    override fun clear(sourceId: SourceId) {
        check(
            preferences.edit()
                .remove(preferenceKey(sourceId))
                .remove(dataPreferenceKey(sourceId))
                .remove(credentialsPreferenceKey(sourceId))
                .remove(cookieJarPreferenceKey(sourceId))
                .commit(),
        ) {
            "Could not clear source private data."
        }
    }

    @Synchronized
    private fun clearSourceData(sourceId: SourceId) {
        check(preferences.edit().remove(dataPreferenceKey(sourceId)).commit()) { "Could not clear source session data." }
    }

    private fun preferenceKey(sourceId: SourceId): String = "source_${
        java.security.MessageDigest.getInstance("SHA-256").digest(sourceId.value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }"

    private fun dataPreferenceKey(sourceId: SourceId): String = preferenceKey(sourceId) + "_data"

    private fun credentialsPreferenceKey(sourceId: SourceId): String = preferenceKey(sourceId) + "_login"

    private fun cookieJarPreferenceKey(sourceId: SourceId): String = preferenceKey(sourceId) + "_cookies"

    private fun aad(sourceId: SourceId, purpose: String = "settings") =
        "venera-native-source-$purpose-v1:${sourceId.value}".toByteArray(Charsets.UTF_8)

    private fun sanitizeSourceData(dataJson: String): String {
        val objectValue = org.json.JSONTokener(dataJson).nextValue() as? JSONObject
            ?: throw IllegalArgumentException("Source data must be a JSON object.")
        fun sanitize(value: Any): Any = when (value) {
            is JSONObject -> JSONObject().also { output ->
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!SENSITIVE_KEY.containsMatchIn(key)) output.put(key, sanitize(value.get(key)))
                }
            }
            is org.json.JSONArray -> org.json.JSONArray().also { output ->
                for (index in 0 until value.length()) output.put(sanitize(value.get(index)))
            }
            else -> value
        }
        val sanitized = sanitize(objectValue).toString()
        require(sanitized.toByteArray(Charsets.UTF_8).size <= MAX_SOURCE_DATA_BYTES) {
            "Source session data exceeded the allowed size."
        }
        return sanitized
    }

    private fun loadOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val PREFERENCES = "source_private_settings"
        const val KEY_ALIAS = "venera_native_source_settings"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val NONCE_BYTES = 12
        const val MAX_SOURCE_DATA_BYTES = 256 * 1024
        const val MAX_COOKIE_JAR_BYTES = 64 * 1024
        val SETTING_KEY = Regex("^[A-Za-z0-9_.-]{1,80}$")
        val SENSITIVE_KEY = Regex("password|passwd|pwd", RegexOption.IGNORE_CASE)
    }
}
