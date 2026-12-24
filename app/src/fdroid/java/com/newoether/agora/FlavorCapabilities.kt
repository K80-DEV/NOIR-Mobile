package com.newoether.agora

/**
 * Play policy rejects the accessibility, overlay, screen-timeout and package-inspection surface
 * Phone Use depends on, so only the F-Droid flavor ships the feature and its permissions.
 */
internal const val PHONE_USE_SUPPORTED = true

/** Only the F-Droid variant may request access to the device-wide shared volume. */
internal const val SHARED_STORAGE_SUPPORTED = true

/** The Play Store does not allow apps to install their own updates. */
internal const val SELF_UPDATE_SUPPORTED = true
