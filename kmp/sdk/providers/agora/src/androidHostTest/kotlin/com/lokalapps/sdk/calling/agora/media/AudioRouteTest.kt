package com.lokalapps.sdk.calling.agora.media

import android.media.AudioDeviceInfo
import com.lokalapps.sdk.calling.AudioDevice
import com.lokalapps.sdk.calling.AudioRoute
import io.agora.rtc2.Constants
import kotlin.test.*

/** Agora's Android route codes as the SDK's routes. */
class AudioRouteTest {
    @Test fun eachAgoraRouteMapsToItsKindOfDevice() {
        assertEquals(AudioRoute.EARPIECE, audioRouteOf(Constants.AUDIO_ROUTE_EARPIECE))
        assertEquals(AudioRoute.SPEAKER, audioRouteOf(Constants.AUDIO_ROUTE_SPEAKERPHONE))
        assertEquals(AudioRoute.SPEAKER, audioRouteOf(Constants.AUDIO_ROUTE_LOUDSPEAKER))
        assertEquals(AudioRoute.WIRED_HEADSET, audioRouteOf(Constants.AUDIO_ROUTE_HEADSET))
        assertEquals(AudioRoute.WIRED_HEADSET, audioRouteOf(Constants.AUDIO_ROUTE_HEADSETNOMIC))
        assertEquals(AudioRoute.BLUETOOTH, audioRouteOf(Constants.AUDIO_ROUTE_BLUETOOTH_DEVICE_HFP))
        assertEquals(AudioRoute.BLUETOOTH, audioRouteOf(Constants.AUDIO_ROUTE_BLUETOOTH_DEVICE_A2DP))
        assertEquals(AudioRoute.USB, audioRouteOf(Constants.AUDIO_ROUTE_USB_HEADSET))
        assertEquals(AudioRoute.OTHER, audioRouteOf(Constants.AUDIO_ROUTE_HDMI))
        // "Default" says nothing about the device, so the route stays as it was.
        assertNull(audioRouteOf(Constants.AUDIO_ROUTE_DEFAULT))
    }

    @Test fun androidDevicesBecomeOneEntryPerRouteWithHeadsetNames() {
        val listed = audioDevices(listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to "OnePlus Buds 3",
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "OnePlus Buds 3",
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to "V2401",
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE to "V2401",
            AudioDeviceInfo.TYPE_TELEPHONY to null,
        ), phone = "V2401")
        assertEquals(listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER), AudioDevice(AudioRoute.BLUETOOTH, "OnePlus Buds 3")), listed)
        // Without the Bluetooth permission, Android gives the phone's model as the headset's name.
        assertEquals(listOf(AudioDevice(AudioRoute.BLUETOOTH)), audioDevices(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "V2401"), phone = "V2401"))
    }

    @Test fun aWiredOrUsbHeadsetHidesTheEarpiece() {
        val builtIn = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE to "V2401", AudioDeviceInfo.TYPE_BUILTIN_SPEAKER to "V2401")
        // The vivo V2401 lists its earpiece with a USB-C to 3.5 mm adapter in, but won't play a call there.
        assertEquals(listOf(AudioDevice(AudioRoute.SPEAKER), AudioDevice(AudioRoute.WIRED_HEADSET)),
            audioDevices(builtIn + (AudioDeviceInfo.TYPE_WIRED_HEADSET to "V2401"), phone = "V2401"))
        assertEquals(listOf(AudioDevice(AudioRoute.SPEAKER), AudioDevice(AudioRoute.USB, "USB-C Earphones")),
            audioDevices(builtIn + (AudioDeviceInfo.TYPE_USB_HEADSET to "USB-C Earphones"), phone = "V2401"))
        // Out again: the earpiece is back.
        assertEquals(listOf(AudioDevice(AudioRoute.EARPIECE), AudioDevice(AudioRoute.SPEAKER)), audioDevices(builtIn, phone = "V2401"))
    }

    @Test fun everyRouteButOtherHasAnAgoraCode() {
        assertEquals(Constants.AUDIO_ROUTE_EARPIECE, agoraRouteOf(AudioRoute.EARPIECE))
        assertEquals(Constants.AUDIO_ROUTE_SPEAKERPHONE, agoraRouteOf(AudioRoute.SPEAKER))
        assertEquals(Constants.AUDIO_ROUTE_BLUETOOTH_DEVICE_HFP, agoraRouteOf(AudioRoute.BLUETOOTH))
        assertNull(agoraRouteOf(AudioRoute.OTHER))
    }
}
