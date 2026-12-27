package com.droiddeck.launcher.ui

import android.graphics.Color
import android.hardware.input.InputManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.*

internal class RemoteControllerActivity : ComponentActivity(), InputManager.InputDeviceListener {
    private var pad: PadBridge? = null
    private var controls: OnScreenControls? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = RemotePad.link
        if (link == null || link.hosting || !link.connected) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val bridge = PadBridge.sender(cacheDir, link::send)
        bridge.setStickDeadZone(ControllerPrefs.deadZone(this))
        pad = bridge
        getSystemService(InputManager::class.java).registerInputDeviceListener(this, null)
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.rgb(15, 22, 32))
        val library = InputLibraries.read(this)
        val saved = library.activeLayout(false, InputRole.PRIMARY)
        if (saved != null) {
            bridge.setInputRouter(InputRouter(PadOnlyOutput))
            bridge.setInputProfile(library.compileActive(false).onScreenOnly())
        }
        val layout = saved ?: InputStockLayouts.layouts().first { it.id == DeckPanel.GAMEPAD.layout }
        controls = OnScreenControls(this, bridge).also {
            it.updateLayout(layout)
            root.addView(it)
        }
        val status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setPadding(24, 18, 24, 18)
            setOnClickListener { finish() }
        }
        root.addView(status, FrameLayout.LayoutParams(-2, -2, android.view.Gravity.CENTER))
        setContentView(root)
        status.post(object : Runnable {
            override fun run() {
                if (isDestroyed || isFinishing) return
                if (link !== RemotePad.link || link.failed || link.verification != null) {
                    finish()
                    return
                }
                status.setText(if (link.connected) R.string.remote_controller else R.string.remote_retry)
                status.postDelayed(this, 500)
            }
        })
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        (event.keyCode != KeyEvent.KEYCODE_BACK && pad?.onKeyEvent(event) == true) || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        pad?.onMotionEvent(event) == true || super.dispatchGenericMotionEvent(event)

    override fun onPause() {
        controls?.releaseAll()
        pad?.releaseAll()
        super.onPause()
    }

    override fun onDestroy() {
        getSystemService(InputManager::class.java).unregisterInputDeviceListener(this)
        pad?.stop()
        super.onDestroy()
    }

    override fun onInputDeviceRemoved(deviceId: Int) { pad?.onDeviceRemoved(deviceId) }
    override fun onInputDeviceAdded(deviceId: Int) = Unit
    override fun onInputDeviceChanged(deviceId: Int) = Unit
}
