package py.german.rokid.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Only a revocable gateway pairing token; no OpenAI API key in the mobile app. */
private class SecureTokenStore(private val ALIAS: String, private val preferences: String) {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val found = store.getKey(ALIAS, null) as? SecretKey
        if (found != null) return found
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun save(context: Context, token: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(preferences, Context.MODE_PRIVATE).edit()
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("token", Base64.encodeToString(data, Base64.NO_WRAP)).apply()
    }
    fun load(context: Context): String {
        return try {
        val prefs = context.getSharedPreferences(preferences, Context.MODE_PRIVATE)
        val iv = prefs.getString("iv", null) ?: return ""
        val data = prefs.getString("token", null) ?: return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
    } catch (_: Exception) { "" }
    }
    fun clear(context: Context) {
        context.getSharedPreferences(preferences, Context.MODE_PRIVATE).edit().clear().apply()
    }
}

object PairingStore {
    private val store = SecureTokenStore("rokid-native-pairing-v1", "pairing")
    fun save(context: Context, token: String) = store.save(context, token)
    fun load(context: Context): String = store.load(context)
    fun clear(context: Context) = store.clear(context)
}

/** Rokid-issued, revocable authorization only. Never a password or account credential. */
object RokidAuthStore {
    private val store = SecureTokenStore("rokid-hub-authorization-v1", "rokid_authorization")
    fun save(context: Context, token: String) = store.save(context, token)
    fun load(context: Context): String? = store.load(context).takeIf { it.isNotBlank() }
    fun clear(context: Context) = store.clear(context)
}
