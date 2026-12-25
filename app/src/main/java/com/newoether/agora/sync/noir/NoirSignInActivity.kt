package com.newoether.agora.sync.noir

import android.app.Activity
import android.os.Bundle
import com.newoether.agora.AgoraApplication

/** The browser opens this after a sign-in with a passkey. The app below it is where the user left it. */
class NoirSignInActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent?.data
        if (link?.isHierarchical == true) {
            // Not started yet: then the sign-in it belongs to is gone as well.
            val ready = runCatching { (application as AgoraApplication).requireContainer() }.getOrNull()
            ready?.noir?.browserReturned(link.getQueryParameter("code"), link.getQueryParameter("state"))
        }
        // After a restart of the app in between, there is nothing below this. Then open the app.
        if (isTaskRoot) packageManager.getLaunchIntentForPackage(packageName)?.let(::startActivity)
        finish()
    }
}
