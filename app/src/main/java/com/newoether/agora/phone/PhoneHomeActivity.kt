package com.newoether.agora.phone

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.lifecycleScope
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What the background screen shows before an app is open. Without it the screen is black, which an AI takes for a
 * failure. Lists the apps that the AI may use, so that it can see and tap them like on any phone.
 *
 * Only the shell may start it, see the manifest, and it closes itself anywhere but on the background screen.
 */
class PhoneHomeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val runtime = runCatching { (application as AgoraApplication).requireContainer().phoneUse }.getOrNull()
        @Suppress("DEPRECATION")
        val here = (if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay)?.displayId ?: Display.DEFAULT_DISPLAY
        if (runtime == null || here == Display.DEFAULT_DISPLAY || runtime.background.value?.displayId != here) {
            finish()
            return
        }
        // Behind it there is only the black screen.
        onBackPressedDispatcher.addCallback(this) { }
        lifecycleScope.launch { runtime.background.collect { if (it == null) finish() } }
        setContent {
            PhoneOverlayTheme(runtime.settings) {
                val apps by produceState<List<PhoneApp>?>(null) { value = runtime.homeApps() }
                PhoneHome(apps, icon = ::icon, open = runtime::openOnBackground)
            }
        }
    }

    private suspend fun icon(packageName: String): ImageBitmap? = withContext(Dispatchers.IO) {
        try {
            packageManager.getApplicationIcon(packageName).toBitmap(ICON_PX, ICON_PX).asImageBitmap()
        } catch (_: PackageManager.NameNotFoundException) { null }
    }

    private companion object { const val ICON_PX = 144 }
}

@Composable
internal fun PhoneHome(apps: List<PhoneApp>?, icon: suspend (String) -> ImageBitmap?, open: (PhoneApp) -> Unit) {
    // Opening takes a moment, and a screen that looks the same would seem not to have noticed the tap.
    var opening by remember { mutableStateOf<PhoneApp?>(null) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            Text(
                stringResource(R.string.phone_home_title), Modifier.padding(top = 28.dp, start = 4.dp),
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary,
            )
            Text(
                opening?.let { stringResource(R.string.phone_home_opening, it.label) } ?: stringResource(R.string.phone_home_hint),
                Modifier.padding(top = 4.dp, bottom = 12.dp, start = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyVerticalGrid(
                GridCells.Adaptive(76.dp), Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(apps.orEmpty(), key = { it.packageName }) { app ->
                    Column(
                        Modifier.clickable { opening = app; open(app) }.padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val picture by produceState<ImageBitmap?>(null, app) { value = icon(app.packageName) }
                        Box(Modifier.size(48.dp)) { picture?.let { Image(it, null, Modifier.fillMaxSize()) } }
                        Text(app.label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
