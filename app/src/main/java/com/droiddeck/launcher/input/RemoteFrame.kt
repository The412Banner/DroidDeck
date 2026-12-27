package com.droiddeck.launcher.input

import java.io.DataInput
import java.io.DataOutput

internal object RemoteFrame {
    const val MAGIC = 0x44445002

    fun write(out: DataOutput, pad: PadState) {
        var mask = 0
        for (button in 0..PadState.QAM) if (pad.isDown(button)) mask = mask or (1 shl button)
        if (pad.up) mask = mask or 0x10000
        if (pad.right) mask = mask or 0x20000
        if (pad.down) mask = mask or 0x40000
        if (pad.left) mask = mask or 0x80000
        out.writeInt(mask)
        out.writeFloat(pad.leftX)
        out.writeFloat(pad.leftY)
        out.writeFloat(pad.rightX)
        out.writeFloat(pad.rightY)
        out.writeFloat(pad.leftTrigger)
        out.writeFloat(pad.rightTrigger)
    }

    fun read(input: DataInput): PadState {
        val mask = input.readInt()
        require(mask and 0xf3fff.inv() == 0)
        return PadState().apply {
            for (button in 0..PadState.QAM) press(button, mask and (1 shl button) != 0)
            up = mask and 0x10000 != 0
            right = mask and 0x20000 != 0
            down = mask and 0x40000 != 0
            left = mask and 0x80000 != 0
            leftX = input.axis()
            leftY = input.axis()
            rightX = input.axis()
            rightY = input.axis()
            leftTrigger = input.axis(0f)
            rightTrigger = input.axis(0f)
        }
    }

    private fun DataInput.axis(min: Float = -1f) = readFloat().also { require(it in min..1f) }
}
