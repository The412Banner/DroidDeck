package com.droiddeck.launcher.input

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [JoyConPadTest.RecordingWriter::class])
class RemoteTouchBindingsTest {
    private var sent = PadState()
    private val bridge = PadBridge.sender(RuntimeEnvironment.getApplication().cacheDir) { sent = PadState().apply { copyFrom(it) } }
    private val swapped = mapOf(InputControl.A to InputAction.Native(InputControl.X))
    private val saved = InputProfile("test",
        bindings = mapOf(InputRole.PHYSICAL to swapped),
        elements = mapOf(InputRole.PRIMARY to mapOf(
            "custom-1" to InputAction.Native(InputControl.B), "custom-2" to InputAction.Keys(listOf(57)))))

    init {
        bridge.setInputRouter(InputRouter(PadOnlyOutput))
        bridge.setInputProfile(saved.onScreenOnly())
    }

    @After fun stop() { bridge.stop() }

    private fun press(id: String) {
        val element = InputSurfaceElement(InputControl.A, .1f, .1f, .2f, .2f, id)
        InputSurfaceSource(bridge, InputRole.PRIMARY, element).update(1f)
    }

    @Test fun aRemappedTouchButtonSendsItsSavedAction() {
        press("custom-1")
        assertTrue(sent.isDown(PadState.B))
        assertFalse(sent.isDown(PadState.A))
    }

    @Test fun keyboardAndUnboundTouchButtonsSendNoControllerInput() {
        press("custom-2")
        press("custom-3")
        for (button in 0 until 16) assertFalse(sent.isDown(button))
    }

    @Test fun theHostAloneMapsTheControllersOwnButtons() {
        assertEquals(InputAction.Native(), saved.onScreenOnly().action(InputRole.PHYSICAL, InputControl.A))
    }
}
