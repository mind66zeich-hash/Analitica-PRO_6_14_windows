package it.coscienza.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import it.coscienza.core.KeyProvider
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Chiavi API cifrate con AES-256-GCM; la chiave di cifratura resta nell'Android Keystore (hardware quando disponibile)
 * e non esce mai dal dispositivo. Su SharedPreferences finisce solo il testo cifrato.
 */
class SecretStore(context: Context) : KeyProvider {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val cache = HashMap<String, String?>()

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    @Synchronized
    fun put(name: String, value: String) {
        val v = value.trim()
        if (v.isEmpty()) {
            prefs.edit().remove(name).apply()
            cache[name] = null
            return
        }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        val enc = c.doFinal(v.toByteArray(Charsets.UTF_8))
        val blob = c.iv + enc
        prefs.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
        cache[name] = v
    }

    @Synchronized
    fun get(name: String): String? {
        if (cache.containsKey(name)) return cache[name]
        val stored = prefs.getString(name, null)
        val plain = if (stored == null) null else try {
            val blob = Base64.decode(stored, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, blob, 0, 12))
            String(c.doFinal(blob, 12, blob.size - 12), Charsets.UTF_8)
        } catch (e: Exception) {
            null // chiave del Keystore persa (reinstallazione, ripristino): la chiave API va reinserita
        }
        cache[name] = plain
        return plain
    }

    fun has(name: String): Boolean = !get(name).isNullOrBlank()

    override fun key(provider: String): String? = get(provider)

    companion object {
        private const val ALIAS = "coscienza_secrets_v1"
    }
}
