package local.humset

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uniffi.humset_core.CoreException
import uniffi.humset_core.Session

/** Who is signed in. [own]: here on the phone, rather than through the Mac. */
data class Who(val own: Boolean, val name: String? = null, val handle: String? = null, val photo: String? = null, val expired: Boolean = false)

/**
 * The YouTube account, used for the library and likes only; songs are always looked up without it.
 * What Google hands over after signing in is kept encrypted with a key that never leaves this phone.
 */
class AccountManager(private val app: App, private val client: CoreClient) {
    private val core get() = client.core
    private val file = File(app.noBackupFilesDir, "account")
    private val prefs = app.getSharedPreferences("account", 0)
    val who = MutableStateFlow<Who?>(null)

    /** At launch, before the first page loads. */
    fun restore() {
        if (core.ownAccount()) {
            val cookie = runCatching { open(file.readBytes()) }.getOrNull()
            if (cookie != null) core.setSession(Session(cookie, 0u)) else core.signOut()
        }
        refresh()
    }

    /** Look again: the Mac may have started or stopped sharing. */
    fun refresh() {
        if (!core.signedIn()) { who.value = null; forget(); return }
        val own = core.ownAccount()
        if (who.value?.own == own && who.value?.name != null) return
        who.value = Who(own, prefs.getString("name", null), prefs.getString("handle", null), prefs.getString("photo", null)).takeIf { prefs.getBoolean("own", !own) == own } ?: Who(own)
        app.scope.launch {
            try {
                val a = client.call { core.account(it) }
                if (!core.signedIn()) return@launch
                who.value = Who(core.ownAccount(), a.name, a.handle, a.photo)
                prefs.edit().putString("name", a.name).putString("handle", a.handle).putString("photo", a.photo).putBoolean("own", own).apply()
            } catch (e: CoreException.SignedOut) {
                who.update { it?.copy(expired = true) }
            } catch (_: Throwable) {
                // Offline, or YouTube is slow: the name can wait.
            }
        }
    }

    fun signIn(cookie: String) {
        runCatching { file.writeBytes(seal(cookie)) }.onFailure { app.say("Signed in, but only until Humset Music closes: this phone couldn't keep it safely.") }
        forget()
        who.value = null
        core.signIn(Session(cookie, 0u))
        changed()
        app.say("You're signed in. Your library is on its way.")
    }

    fun signOut() {
        file.delete()
        forget()
        who.value = null
        core.signOut()
        changed()
    }

    private fun forget() = prefs.edit().clear().apply()

    private fun changed() {
        app.nav.pages.evictAll()
        app.sync.generation.update { it + 1 }
        refresh()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
            generateKey()
        }
    }

    private fun seal(text: String): ByteArray {
        val c = Cipher.getInstance(WAY).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return byteArrayOf(c.iv.size.toByte()) + c.iv + c.doFinal(text.toByteArray())
    }

    private fun open(sealed: ByteArray): String {
        val n = sealed[0].toInt()
        val c = Cipher.getInstance(WAY).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 1, n)) }
        return String(c.doFinal(sealed, 1 + n, sealed.size - 1 - n))
    }

    private companion object {
        const val ALIAS = "humset.account"
        const val WAY = "AES/GCM/NoPadding"
    }
}
