// The door to the hidden contacts. Android asks for a fingerprint, a face or the PIN: this app never sees them.
// It is a door, not a safe: the files behind it are protected by Android only, as all files of an app are.
package contacts.app.data

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import contacts.app.R

// So long the app can be left without being asked again: to call somebody, for example
private const val AWAY = 60_000L

// From the main thread
class Lock(context: Context, private val settings: Settings) {
    private val guard = context.getSystemService(KeyguardManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    // false: the phone has no PIN, pattern or password, so there is nothing to ask for
    var isPossible by mutableStateOf(guard.isDeviceSecure)
        private set
    private var isOpen by mutableStateOf(false)
    private var leftAt: Long? = null
    private var asking: CancellationSignal? = null

    val isOn get() = settings.lockHidden && isPossible
    val isLocked get() = isOn && !isOpen

    // The app is not on the screen any more
    fun left() {
        if (power.isInteractive) leftAt = SystemClock.elapsedRealtime() else isOpen = false
    }

    fun back() {
        isPossible = guard.isDeviceSecure
        leftAt?.let { if (SystemClock.elapsedRealtime() - it > AWAY) isOpen = false }
        leftAt = null
    }

    // context: of the activity in front
    fun ask(context: Context, onFailed: () -> Unit, then: () -> Unit) {
        asking?.cancel()
        val signal = CancellationSignal()
        asking = signal
        val answer = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                isOpen = true
                then()
            }

            override fun onAuthenticationError(code: Int, text: CharSequence?) {
                // Closed by the user or because the app was left: nobody has to be told
                if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) onFailed()
            }
        }
        try {
            BiometricPrompt.Builder(context)
                .setTitle(context.getString(R.string.unlock_hidden))
                .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
                .build()
                .authenticate(signal, context.mainExecutor, answer)
        } catch (e: RuntimeException) {
            Log.w("Contacts", "Android can't ask", e)
            onFailed()
        }
    }
}
