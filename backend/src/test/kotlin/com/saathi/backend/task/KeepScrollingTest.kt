package com.saathi.backend.task

import com.saathi.protocol.ActionResult
import com.saathi.protocol.ActionStatus
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.OpenApp
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.TaskOutcome
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KeepScrollingTest {

    private class Phone(private val answer: (DeviceAction, Int) -> ActionStatus) : TaskScope {
        val actions = mutableListOf<DeviceAction>()
        val said = mutableListOf<String>()
        override suspend fun act(action: DeviceAction): ActionResult {
            actions += action
            return ActionResult("r", answer(action, actions.size))
        }
        override suspend fun say(text: String, inUserLanguage: Boolean) { said += text }
    }

    @Test
    fun keepsScrollingUntilStopped() = runTest {
        val phone = Phone { _, n -> if (n <= 5) ActionStatus.OK else ActionStatus.CANCELLED }
        assertEquals(TaskOutcome.STOPPED, KeepScrolling(everyMs = 10).run(phone))
        assertEquals(6, phone.actions.size)
        assertTrue(phone.actions.all { it is ScrollScreen })
        assertTrue(phone.said.isEmpty())
    }

    @Test
    fun opensTheNamedAppFirst() = runTest {
        val phone = Phone { _, n -> if (n <= 3) ActionStatus.OK else ActionStatus.CANCELLED }
        KeepScrolling(OpenApp("यूट्यूब", appKey = "youtube"), everyMs = 10, appOpenMs = 0).run(phone)
        assertEquals(OpenApp("यूट्यूब", appKey = "youtube"), phone.actions.first())
        assertTrue(phone.actions.drop(1).all { it is ScrollScreen })
    }

    @Test
    fun givesUpWhereNothingScrolls() = runTest {
        val phone = Phone { _, _ -> ActionStatus.ERROR }
        assertEquals(TaskOutcome.FAILED, KeepScrolling(everyMs = 10).run(phone))
        assertEquals(2, phone.actions.size, "two failures in a row, not forever")
        assertEquals(1, phone.said.size)
    }

    @Test
    fun stopsOnItsOwnAfterALongWhile() = runTest {
        val phone = Phone { _, _ -> ActionStatus.OK }
        assertEquals(TaskOutcome.DONE, KeepScrolling(everyMs = 10, maxScrolls = 4).run(phone))
        assertEquals(4, phone.actions.size)
    }
}
