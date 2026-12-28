package com.newoether.agora.ears

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.newoether.agora.applock.AppLockActivity

/**
 * One fingerprint, face or PIN, and the assistant may answer on the locked phone until listening ends. Shows nothing itself.
 * On a locked phone, unlocking it is the proof. Otherwise the phone asks, because it may be somebody else who holds it.
 */
class EarsTrustActivity : ComponentActivity() {
    private val confirm = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (it.resultCode == RESULT_OK) passed() else finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        if (savedInstanceState != null) return
        val guard = getSystemService(KeyguardManager::class.java)
        // Not locked "enough" means that a watch or a place keeps the phone open. That is no proof.
        if (!guard.isDeviceLocked) return confirm.launch(AppLockActivity.confirm(this))
        guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = passed()
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
        })
    }

    private fun passed() {
        EarsService.source(this)?.trust()
        finish()
    }

    internal companion object {
        fun intent(context: Context): Intent = Intent(context, EarsTrustActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
