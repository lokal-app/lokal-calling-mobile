package com.lokalapps.sdk.calling.internal.ringing

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.os.Build

/**
 * Whether the app's manifest removed the SDK's `USE_FULL_SCREEN_INTENT`, so a call rings as a notification only on
 * purpose. Whether full screen is on otherwise is Lokal Core's `Permissions.state(Permission.FullScreen)`, which also
 * reads Xiaomi's and vivo's own lock-screen switch.
 */
internal object AndroidFullScreen {
    fun removedByApp(app: Application): Boolean {
        // Android 9 and older don't need the permission.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.packageManager.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        }
        return info.requestedPermissions?.contains(Manifest.permission.USE_FULL_SCREEN_INTENT) != true
    }
}
