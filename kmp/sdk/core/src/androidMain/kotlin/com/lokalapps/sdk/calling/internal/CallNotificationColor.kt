package com.lokalapps.sdk.calling.internal

import android.content.Context
import androidx.core.content.ContextCompat
import com.lokalapps.sdk.calling.core.R

/** The call notifications' accent color: the app's `lokal_calling_notification_color`, else Android's default. */
internal fun Context.callNotificationColor(): Int = ContextCompat.getColor(this, R.color.lokal_calling_notification_color)
