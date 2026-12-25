package com.newoether.agora.applock

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.R
import com.newoether.agora.assistant.NoirAssistantService
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.ui.theme.MainActivityTheme

/** Asks for the phone's fingerprint, face, PIN, pattern or password. NOIR never sees any of them. */
class AppLockActivity : ComponentActivity() {
    private val language = ActivityLanguage()
    private var secure by mutableStateOf(true)
    private var asking = false
    private var askedByItself = false
    private var question: CancellationSignal? = null
    private val confirms get() = intent.getBooleanExtra(CONFIRM, false)
    private val lock by lazy { AppLock.get(this) }

    private val credential = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        asking = false
        if (it.resultCode == RESULT_OK) passed() else if (confirms) finish()
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(language.attach(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        askedByItself = savedInstanceState != null
        enableEdgeToEdge()
        AppLockGuard.hideInAppSwitcher(this, true)
        // Back must not lead to what is below.
        onBackPressedDispatcher.addCallback(this) { if (confirms) finish() else moveTaskToBack(true) }
        setContent {
            MainActivityTheme(SettingsManager(applicationContext), window) { _, _, _ ->
                LockScreen(secure, onUnlock = ::ask, onSettings = {
                    runCatching { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                })
            }
        }
    }

    override fun onResume() {
        super.onResume()
        secure = AppLock.available(this)
        // Another one of these may have been answered on top of this one.
        if (!confirms && !lock.locked) return finish()
        if (secure && !asking && !askedByItself) {
            askedByItself = true
            ask()
        }
    }

    override fun onStop() {
        super.onStop()
        // While asking, the phone may show its PIN on a screen of its own.
        if (!isChangingConfigurations && !asking) askedByItself = false
    }

    override fun onDestroy() {
        question?.cancel()
        super.onDestroy()
    }

    private fun ask() {
        if (asking) return
        if (!AppLock.available(this)) {
            secure = false
            return
        }
        asking = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) askWithBiometrics() else askForCredential()
    }

    private val title get() = getString(if (confirms) R.string.lock_confirm else R.string.lock_prompt)

    @RequiresApi(Build.VERSION_CODES.R)
    private fun askWithBiometrics() {
        val signal = CancellationSignal().also { question = it }
        val answer = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                asking = false
                passed()
            }

            override fun onAuthenticationError(code: Int, text: CharSequence) {
                asking = false
                if (confirms) finish()
                // Android ended it, not the user: ask again on the way back.
                if (code == BiometricPrompt.BIOMETRIC_ERROR_CANCELED) askedByItself = false
            }
        }
        runCatching {
            BiometricPrompt.Builder(this).setTitle(title)
                .setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                )
                .build().authenticate(signal, mainExecutor, answer)
        }.onFailure { asking = false }
    }

    @Suppress("DEPRECATION")
    private fun askForCredential() {
        val intent = getSystemService(KeyguardManager::class.java).createConfirmDeviceCredentialIntent(title, null)
        if (intent == null) asking = false else credential.launch(intent)
    }

    private fun passed() {
        lock.unlock()
        setResult(RESULT_OK)
        if (intent.getBooleanExtra(ASSISTANT, false)) NoirAssistantService.open()
        finish()
    }

    internal companion object {
        private const val CONFIRM = "confirm"
        private const val ASSISTANT = "assistant"

        fun over(context: Context): Intent = Intent(context, AppLockActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)

        /** Before the lock is turned on or off. Answers with RESULT_OK. */
        fun confirm(context: Context): Intent = Intent(context, AppLockActivity::class.java).putExtra(CONFIRM, true)

        /** Opens the assistant's panel afterwards. In a task of its own, so that the app below stays in front. */
        fun beforeAssistant(context: Context): Intent = Intent(context, AppLockActivity::class.java).putExtra(ASSISTANT, true)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
            )
    }
}

@Composable
internal fun LockScreen(secure: Boolean, onUnlock: () -> Unit, onSettings: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.Lock, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.lock_locked), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            if (secure) {
                Button(onUnlock) { Text(stringResource(R.string.lock_unlock)) }
            } else {
                Text(stringResource(R.string.lock_none), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onSettings) { Text(stringResource(R.string.lock_settings)) }
            }
        }
    }
}
