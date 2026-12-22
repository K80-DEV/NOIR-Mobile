package com.newoether.agora.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R

@Composable
fun DocumentationFab(docPath: String, modifier: Modifier = Modifier) {
    var reading by rememberSaveable { mutableStateOf(false) }
    AnimatedActionFab(
        label = stringResource(R.string.documentation),
        icon = Icons.AutoMirrored.Rounded.MenuBook,
        onClick = { reading = true },
        modifier = modifier,
    )
    if (reading) ManualDialog(docPath, onDismiss = { reading = false })
}
