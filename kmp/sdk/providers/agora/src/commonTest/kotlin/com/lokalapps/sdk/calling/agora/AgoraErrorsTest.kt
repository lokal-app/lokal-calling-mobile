package com.lokalapps.sdk.calling.agora

import com.lokalapps.sdk.calling.CallingErrorCode
import kotlin.test.*

class AgoraErrorsTest {
    @Test fun anInvalidAudioTokenReportedByTheLegacyCallbackIsACredentialFailure() {
        val error = assertNotNull(AgoraErrors.audioError(110))
        assertEquals(CallingErrorCode.CREDENTIAL_FAILURE, error.code)
        assertEquals("110", error.providerCode)
        // Expiry can request fresh credentials without ending an established call.
        assertNull(AgoraErrors.audioError(109))
    }

    @Test fun anAudioErrorTheSdkIgnoresIsReportedOncePerCode() {
        val log = com.lokalapps.sdk.core.testkit.RecordingLogger().also { com.lokalapps.sdk.core.logging.Log.setLogger(it) }
        try {
            // Codes no other test uses: the reported set lasts for the app run.
            AgoraErrors.ignoredAudioError(990_001, "call-1")
            AgoraErrors.ignoredAudioError(990_001, "call-2")
            AgoraErrors.ignoredAudioError(990_002, null)
            val reports = log.entries.filter { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.NON_FATAL }
            assertEquals(listOf("990001", "990002"), reports.map { it.extras["error_code"] })
            assertEquals(listOf("agora_audio_error", "agora_audio_error"), reports.map { it.extras["event"] })
            assertEquals(listOf("call-1", ""), reports.map { it.extras["call_id"] })
            assertEquals("agora", reports.first().extras["provider"])
            // Each one is still logged every time.
            assertEquals(3, log.entries.count { it.level == com.lokalapps.sdk.core.testkit.RecordingLogger.Level.WARN })
        } finally {
            com.lokalapps.sdk.core.logging.Log.setLogger(null)
        }
    }

    @Test fun aWrongOrExpiredTokenIsACredentialFailure() {
        for (error in listOf(
            AgoraErrors.signalingLoginFailed(-10005), AgoraErrors.signalingLoginFailed(-10009),
            AgoraErrors.signalingLinkFailed(16), AgoraErrors.signalingLinkFailed(17),
            AgoraErrors.audioConnectionFailed(8), AgoraErrors.audioConnectionFailed(9),
        )) assertEquals(CallingErrorCode.CREDENTIAL_FAILURE, error.code)
        // Agora's own code is kept.
        assertEquals("-10009", AgoraErrors.signalingLoginFailed(-10009).providerCode)
    }

    @Test fun signingInOnAnotherDeviceHasItsOwnCode() {
        val error = AgoraErrors.signalingLinkFailed(27)
        assertEquals(CallingErrorCode.SIGNED_IN_ELSEWHERE, error.code)
        assertEquals("27", error.providerCode)
        // Being removed by the server is a lost connection, with its own message.
        val removed = AgoraErrors.signalingLinkFailed(28)
        assertEquals(CallingErrorCode.CONNECTION_LOST, removed.code)
        assertEquals("Removed by the Agora server.", removed.message)
    }

    @Test fun aRefusedSignInIsAConfigurationError() {
        val link = listOf(4, 5, 18, 20, 33).map { it to AgoraErrors.signalingLinkFailed(it) }
        val login = listOf(-10003, -10006, -10012, -10015, -10016, -10022).map { it to AgoraErrors.signalingLoginFailed(it) }
        for ((code, error) in link + login) {
            assertEquals(CallingErrorCode.INVALID_CONFIGURATION, error.code)
            assertEquals(code.toString(), error.providerCode)
        }
    }

    @Test fun otherCodesKeepTheirGeneralMeaning() {
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, AgoraErrors.signalingLoginFailed(-10001).code)
        assertEquals(CallingErrorCode.CONNECTION_LOST, AgoraErrors.signalingLinkFailed(3).code)
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, AgoraErrors.audioConnectionFailed(5).code)
        assertEquals(CallingErrorCode.PROVIDER_FAILURE, AgoraErrors.localAudioFailed(4).code)
    }

    @Test fun aBusyMicrophoneIsBusy() {
        val error = AgoraErrors.localAudioFailed(3)
        assertEquals(CallingErrorCode.PROVIDER_BUSY, error.code)
        assertEquals("3", error.providerCode)
    }

    @Test fun onlyABusyOrInterruptedMicrophoneComesBackByItself() {
        assertTrue(AgoraErrors.microphoneRecovers(3))
        assertTrue(AgoraErrors.microphoneRecovers(8))
        listOf(1, 2, 4, 5).forEach { assertFalse(AgoraErrors.microphoneRecovers(it), "reason $it") }
        assertEquals(CallingErrorCode.PROVIDER_BUSY, AgoraErrors.localAudioFailed(8).code)
    }

    @Test fun noMicrophonePermissionIsAPermissionError() {
        val error = AgoraErrors.localAudioFailed(2)
        assertEquals(CallingErrorCode.PERMISSION_REQUIRED, error.code)
        assertEquals("2", error.providerCode)
    }

    @Test fun onlyAudioErrorsThatStopTheCallEndIt() {
        listOf(17, 101, 102, 121, 123, 134).forEach { code ->
            val error = assertNotNull(AgoraErrors.audioError(code), "code $code")
            assertEquals(CallingErrorCode.PROVIDER_FAILURE, error.code)
            assertEquals(code.toString(), error.providerCode)
        }
        // Dropped connections, a refused leave, device and token warnings, and unknown codes are logged only.
        listOf(18, 109, 111, 112, 1005, 1008, 1009, 1012, 1018, 99999).forEach { code -> assertNull(AgoraErrors.audioError(code), "code $code") }
    }
}
