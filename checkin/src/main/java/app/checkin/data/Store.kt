package app.checkin.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The app's whole state, kept in one JSON blob in SharedPreferences and mirrored in a StateFlow. */
class Store private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("checkin", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<State> = _state.asStateFlow()

    private fun load(): State =
        prefs.getString(KEY, null)?.let { runCatching { json.decodeFromString(State.serializer(), it) }.getOrNull() } ?: State()

    @Synchronized
    fun update(change: (State) -> State) {
        _state.update(change)
        prefs.edit().putString(KEY, json.encodeToString(State.serializer(), _state.value)).apply()
    }

    fun config(change: (Config) -> Config) = update { it.copy(config = change(it.config)) }

    /** Today's record; yesterday's is replaced by a fresh one. */
    fun today(): Day = state.value.day.let { if (it.date == LocalDate.now().toString()) it else Day(date = LocalDate.now().toString()) }

    fun day(change: (Day) -> Day) = update { it.copy(day = change(today())) }

    fun log(text: String) = update { it.copy(log = (it.log + LogLine(System.currentTimeMillis(), text)).takeLast(80)) }

    fun saveRun(run: Run) = update { it.copy(runs = (it.runs + run).takeLast(15)) }

    fun savePassword(password: String) = update { it.copy(passwordEnc = if (password.isEmpty()) null else Secrets.encrypt(password)) }

    fun creds(): Creds? {
        val s = state.value
        val password = s.passwordEnc?.let(Secrets::decrypt) ?: return null
        return if (s.config.email.isBlank()) null
        else Creds(s.config.email.trim(), password, s.gmailPassEnc?.let(Secrets::decrypt))
    }

    fun saveGmailPassword(password: String) = update {
        it.copy(gmailPassEnc = password.filterNot(Char::isWhitespace).ifEmpty { null }?.let(Secrets::encrypt))
    }

    fun gmailPassword(): String? = state.value.gmailPassEnc?.let(Secrets::decrypt)

    companion object {
        private const val KEY = "state"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        @Volatile private var instance: Store? = null
        fun get(context: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(context.applicationContext).also { instance = it }
        }
    }
}

/** AES-256-GCM with a key held by the Android keystore, so the password is never stored readable. */
object Secrets {
    private const val ALIAS = "checkin-login"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(sealed: String): String? = runCatching {
        val b = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        String(c.doFinal(b, 12, b.size - 12))
    }.getOrNull()
}
