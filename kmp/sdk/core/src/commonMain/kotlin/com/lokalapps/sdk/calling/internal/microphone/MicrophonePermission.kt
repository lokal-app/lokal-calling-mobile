package com.lokalapps.sdk.calling.internal.microphone

import com.lokalapps.sdk.calling.CallingError
import com.lokalapps.sdk.calling.CallingErrorCode
import com.lokalapps.sdk.core.permissions.Permission
import com.lokalapps.sdk.core.permissions.PermissionState
import com.lokalapps.sdk.core.permissions.PermissionStep
import com.lokalapps.sdk.core.permissions.Permissions

/** The OS microphone permission. Tests replace it with a fake. */
internal interface SystemMicrophone {
    /** The permission now. Never asks the user. */
    suspend fun state(): PermissionState
    /**
     * Shows the OS prompt and returns the permission after the user's answer. Returns at once when it's granted, when
     * the OS won't ask, or can't now. Never opens a settings page. Callers asking while a prompt shows share its answer.
     */
    suspend fun request(): PermissionState
}

/** Each platform's real permission, from Lokal Core. */
internal expect val platformMicrophone: SystemMicrophone

/** The microphone through Lokal Core's [Permissions], which shows one prompt at a time for every SDK and the app. */
internal object CoreMicrophone : SystemMicrophone {
    override suspend fun state() = Permissions.state(Permission.Microphone)

    /**
     * Takes Core's next step only when it's the OS dialog: a call doesn't send the user into settings. The app offers
     * that, with Core's `Permissions.request`.
     */
    override suspend fun request() = Permissions.request(Permission.Microphone) { step -> step is PermissionStep.ShowDialog }
}

/**
 * The error for a call the microphone wasn't allowed for: off, because the user refused the prompt or the OS won't
 * ask any more; or unavailable, because the app isn't set up for it.
 */
internal fun microphoneRefused(permission: PermissionState) = when (permission) {
    PermissionState.UNAVAILABLE -> CallingError(
        CallingErrorCode.INVALID_CONFIGURATION,
        "The app isn't set up for the microphone: Android's manifest needs RECORD_AUDIO, and iOS needs " +
            "NSMicrophoneUsageDescription and Lokal Core's core-permissions-microphone module.",
    )
    else -> CallingError(
        CallingErrorCode.PERMISSION_REQUIRED,
        "Microphone permission is required. Ask for it with Lokal Core's Permissions.request(Permission.Microphone).",
    )
}
