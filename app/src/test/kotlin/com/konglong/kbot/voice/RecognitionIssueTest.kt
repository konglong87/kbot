package com.konglong.kbot.voice

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecognitionIssueTest {
    @Test
    fun `系统错误码归类`() {
        assertEquals(RecognitionIssue.NO_SPEECH, RecognitionIssue.fromCode(6))
        assertEquals(RecognitionIssue.NO_SPEECH, RecognitionIssue.fromCode(7))
        assertEquals(RecognitionIssue.PERMISSION, RecognitionIssue.fromCode(9))
        assertEquals(RecognitionIssue.NETWORK, RecognitionIssue.fromCode(2))
        assertEquals(RecognitionIssue.LANGUAGE, RecognitionIssue.fromCode(13))
        assertEquals(RecognitionIssue.BUSY, RecognitionIssue.fromCode(8))
        assertEquals(RecognitionIssue.AUDIO, RecognitionIssue.fromCode(3))
        assertEquals(RecognitionIssue.OTHER, RecognitionIssue.fromCode(5))
        assertEquals(RecognitionIssue.OTHER, RecognitionIssue.fromCode(999))
    }

    @Test
    fun `只有离线包缺失或联网问题才值得换在线识别重试`() {
        assertTrue(RecognitionIssue.LANGUAGE.worthOnlineRetry)
        assertTrue(RecognitionIssue.NETWORK.worthOnlineRetry)
        assertFalse(RecognitionIssue.NO_SPEECH.worthOnlineRetry)
        assertFalse(RecognitionIssue.PERMISSION.worthOnlineRetry)
        assertFalse(RecognitionIssue.BUSY.worthOnlineRetry)
    }
}
