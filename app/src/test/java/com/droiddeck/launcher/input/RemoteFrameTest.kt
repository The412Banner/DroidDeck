package com.droiddeck.launcher.input

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import org.junit.Assert.*
import org.junit.Test

class RemoteFrameTest {
    private fun encode(vararg frames: PadState) = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { out -> frames.forEach { RemoteFrame.write(out, it) } }
    }.toByteArray()

    @Test fun fullStateAndRelease() {
        val held = PadState().apply {
            press(PadState.A, true)
            press(PadState.GUIDE, true)
            press(PadState.QAM, true)
            left = true
            down = true
            leftX = -1f
            leftY = .5f
            rightX = .25f
            rightY = -.75f
            leftTrigger = 1f
            rightTrigger = .125f
        }
        val bytes = encode(held, PadState())
        assertEquals(56, bytes.size)
        val input = DataInputStream(bytes.inputStream())
        val first = RemoteFrame.read(input)
        assertTrue(first.isDown(PadState.GUIDE))
        assertTrue(first.left && first.down && !first.up && !first.right)
        assertArrayEquals(encode(held), encode(first))
        assertArrayEquals(ByteArray(28), encode(RemoteFrame.read(input)))
        assertEquals(-1, input.read())
    }

    @Test fun invalidFramesAreRejected() {
        for (invalid in listOf(PadState().apply { leftX = Float.NaN },
            PadState().apply { rightY = 1.01f }, PadState().apply { leftTrigger = -.1f })) {
            assertThrows(IllegalArgumentException::class.java) {
                RemoteFrame.read(DataInputStream(encode(invalid).inputStream()))
            }
        }
        assertThrows(EOFException::class.java) {
            RemoteFrame.read(DataInputStream(ByteArray(27).inputStream()))
        }
    }
}
