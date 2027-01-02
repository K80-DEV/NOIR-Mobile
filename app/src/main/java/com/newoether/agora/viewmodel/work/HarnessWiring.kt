package com.newoether.agora.viewmodel.work

import com.newoether.agora.data.SettingsManager
import com.newoether.agora.viewmodel.KeepGoing
import com.newoether.agora.viewmodel.longestResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the harness up to date with the user's choices. */
internal fun startHarness(settings: SettingsManager, scope: CoroutineScope) {
    scope.launch { settings.keepGoing.enabled.collect { KeepGoing.isOn = it } }
    scope.launch { settings.notebook.settings.collect { longestResult = it.result } }
    scope.launch { combine(settings.workChecks.options, settings.developerOptionsEnabled) { all, developer -> all.inUse(developer) }.collect { WorkWatch.options = it } }
    scope.launch { settings.conversationSettings.collect { all -> WorkWatch.unseen = all.filterValues { it.secondLook == false }.keys } }
}
