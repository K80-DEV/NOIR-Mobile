package com.newoether.agora.phone

import android.content.Context
import android.content.Intent
import com.newoether.agora.MainActivity
import com.newoether.agora.NoirApplication

/**
 * The AI sets up Shizuku or Shevery with its control of the phone. That works through the accessibility service, because
 * Shizuku cannot help before it runs. The user sends the message, and gives the last permission.
 */
internal object SetupHelp {
    suspend fun start(context: Context, request: String) {
        val container = (context.applicationContext as NoirApplication).awaitContainer() ?: return
        val store = container.settingsRepository.phoneUseStore
        store.setMode("accessibility")
        store.setEnabled(true)
        // Without the service the AI cannot begin. The user turns it on and comes back.
        val permissions = container.phoneUse.permissions
        val missing = permissions.granted("accessibility").entries.firstOrNull { !it.value }?.key
        if (missing != null) permissions.open(missing)
        else context.startActivity(message(context, request))
    }

    fun message(context: Context, request: String): Intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, "$request\n\n$STEPS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private const val STEPS = "Notes for you, the AI:\n" +
        "- Look first which of the two is installed and what is done already. If neither is, let me choose, then open " +
        "https://shizuku.rikka.app/download/ or https://github.com/HmnDev-Tech/shevery/releases and let me install it. Take it from nowhere else.\n" +
        "- Android 11 and newer, without a computer: Wi-Fi on. Developer options are turned on by tapping the build number seven times in the information about the phone. " +
        "There, turn on USB debugging and Wireless debugging. In Shizuku or Shevery, choose starting with wireless debugging, then pairing. In Wireless debugging, open " +
        "\"Pair device with pairing code\" and keep that window open. Pull down the notifications and enter the six digits into the notification of Shizuku or Shevery. Then go back and press Start.\n" +
        "- Names differ from phone to phone. Read the screen before every tap. Change nothing else.\n" +
        "- Android 10 and older need a computer. Then explain it to me instead.\n" +
        "- If I have to enter my PIN, or Android or Shizuku asks whether an app gets access, stop and let me answer.\n" +
        "- At the end, tell me to choose \"Shizuku/Shevery\" in NOIR under Settings, Phone Use, and to give access there."
}
