package com.konglong.kbot.core.session

import com.konglong.kbot.core.session.SessionState.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SessionStateMachineTest {
    private fun next(s: SessionState, i: SessionInput) = SessionStateMachine.next(s, i)

    @Test
    fun `一轮正常跑完`() {
        assertEquals(RUNNING, next(IDLE, SessionInput.Start))
        assertEquals(AWAITING_CONFIRMATION, next(RUNNING, SessionInput.NeedConfirmation))
        assertEquals(RUNNING, next(AWAITING_CONFIRMATION, SessionInput.ConfirmationResolved))
        assertEquals(COMPLETED, next(RUNNING, SessionInput.Finish))
        assertEquals(RUNNING, next(COMPLETED, SessionInput.Start))
    }

    @Test
    fun `停止和失败只对活跃状态有效`() {
        assertEquals(IDLE, next(RUNNING, SessionInput.Stop))
        assertEquals(IDLE, next(AWAITING_CONFIRMATION, SessionInput.Stop))
        assertEquals(FAILED, next(AWAITING_CONFIRMATION, SessionInput.Fail("x")))
        assertNull(next(IDLE, SessionInput.Stop))
        assertNull(next(COMPLETED, SessionInput.Fail("x")))
    }

    @Test
    fun `运行中不能再开始`() {
        assertNull(next(RUNNING, SessionInput.Start))
        assertNull(next(AWAITING_CONFIRMATION, SessionInput.Start))
        assertNull(next(IDLE, SessionInput.Finish))
    }
}
