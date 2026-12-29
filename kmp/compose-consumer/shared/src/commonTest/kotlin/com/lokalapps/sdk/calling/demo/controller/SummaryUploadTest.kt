package com.lokalapps.sdk.calling.demo.controller

import com.lokalapps.sdk.calling.CallSummaryUpload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SummaryUploadTest {
    @Test fun eachReplyIsTheSdksAnswerAndThrowFails() {
        assertEquals(CallSummaryUpload.SENT, answerUpload(UploadReply.SENT))
        assertEquals(CallSummaryUpload.TRY_LATER, answerUpload(UploadReply.TRY_LATER))
        assertEquals(CallSummaryUpload.GIVE_UP, answerUpload(UploadReply.GIVE_UP))
        assertFailsWith<IllegalStateException> { answerUpload(UploadReply.THROW) }
    }

    @Test fun aTryNamesTheCallAndTheUserOfItsSummary() {
        assertEquals(UploadTry("call-7", "1001", UploadReply.SENT), uploadTry("""{"call_id":"call-7","user_id":"1001"}""", UploadReply.SENT))
        assertEquals(UploadTry("call-8", null, UploadReply.GIVE_UP), uploadTry("""{"call_id":"call-8","user_id":null}""", UploadReply.GIVE_UP))
        assertEquals(UploadTry("unknown", null, UploadReply.TRY_LATER), uploadTry("not json", UploadReply.TRY_LATER))
    }

    @Test fun aTrySaysWhetherItsSummaryCarriedTheSamples() {
        val with = uploadTry("""{"call_id":"c","user_id":"1","timeline":{"samples":[{},{}],"samples_included":true}}""", UploadReply.SENT)
        assertEquals("2 samples", with.samplesText())
        val without = uploadTry("""{"call_id":"c","user_id":"1","timeline":{"samples":[],"samples_included":false}}""", UploadReply.SENT)
        assertEquals("samples left out", without.samplesText())
        assertEquals("samples unknown", uploadTry("not json", UploadReply.SENT).samplesText())
    }
}
