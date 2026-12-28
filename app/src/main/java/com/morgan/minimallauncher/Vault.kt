package com.morgan.minimallauncher

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A sign-in kept on this TV only: in a file of its own, so it's in no settings copy or report, and locked with a key that
 * can't leave this TV. [name] names both. Every name goes in [ALL], which is what "Copy to Another TV" leaves out.
 */
internal class Vault(private val name: String) {
    fun prefs(c: Context) = c.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun lock(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(name, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    /** Written to the disk before this returns: a pass changes each time it's used, and losing the new one means signing in again. */
    @Synchronized fun keep(c: Context, key: String, value: String?) {
        val e = prefs(c).edit()
        if (value == null) e.remove(key) else {
            val ci = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, lock()) }
            e.putString(key, Base64.encodeToString(ci.iv + ci.doFinal(value.toByteArray()), Base64.NO_WRAP))
        }
        e.commit()
    }

    @Synchronized fun kept(c: Context, key: String): String? = try {
        prefs(c).getString(key, null)?.let { Base64.decode(it, Base64.NO_WRAP) }?.let { b ->
            String(Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, lock(), GCMParameterSpec(128, b, 0, 12)); doFinal(b, 12, b.size - 12) })
        }
    } catch (e: Exception) { null }

    companion object {
        const val RING = "ring"
        const val XBOX = "xbox_play"
        /** The files these live in. */
        val ALL = setOf("$RING.xml", "$XBOX.xml")
    }
}
