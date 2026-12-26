package io.github.hoford.siegeweave.app

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import io.github.hoford.siegeweave.render.PadAxes
import kotlin.math.hypot

/** Android reports both Xbox and DualShock sticks with positive Y pointing down. */
internal fun stick(
    x: Float,
    y: Float,
): Pair<Float, Float> {
    val length = hypot(x, y)
    if (length <= 0.18f) return 0f to 0f
    val scale = ((length - 0.18f) / 0.82f).coerceAtMost(1f) / length
    return x * scale to y * scale
}

internal class AndroidPad(
    private val activity: Activity,
    private val ui: GameUi,
) : InputManager.InputDeviceListener {
    private val root = activity.window.decorView
    private val devices = activity.getSystemService(InputManager::class.java)
    private val radius = (10 * root.resources.displayMetrics.density).toInt()
    private val cursor =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x66000000)
            setStroke(radius / 4, Color.CYAN)
        }
    private var deviceId = -1
    private var x = -1f
    private var y = 0f
    private var dx = 0f
    private var dy = 0f
    private var steering = false
    private var last = 0L
    private val hide = Runnable { root.overlay.remove(cursor) }

    private val trigger = BuildTrigger()
    private val upgrade = BuildTrigger()
    private val axes = PadAxes()
    private var right = ZERO

    fun listen() {
        devices.registerInputDeviceListener(this, null)
        scan()
    }

    private fun scan() {
        ui.padConnection(
            devices.inputDeviceIds.any { id ->
                val d = devices.getInputDevice(id)
                d != null && !d.isVirtual &&
                    (d.supportsSource(InputDevice.SOURCE_GAMEPAD) || d.supportsSource(InputDevice.SOURCE_JOYSTICK))
            },
        )
    }

    private fun show() {
        if (x < 0) {
            x = root.width / 2f
            y = root.height / 2f
        }
        val cx = x.toInt()
        val cy = y.toInt()
        cursor.setBounds(cx - radius, cy - radius, cx + radius, cy + radius)
        root.overlay.add(cursor)
        root.removeCallbacks(hide)
        root.postDelayed(hide, 3500)
    }

    private val move =
        object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val distance = root.height * (now - last).coerceAtMost(50) / 900f
                last = now
                x = (x + dx * distance).coerceIn(0f, root.width - 1f)
                y = (y + dy * distance).coerceIn(0f, root.height - 1f)
                show()
                root.postOnAnimation(this)
            }
        }

    private fun click() {
        show()
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            activity.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    fun motion(event: MotionEvent): Boolean {
        if ((!event.isFromSource(InputDevice.SOURCE_JOYSTICK) && !event.isFromSource(InputDevice.SOURCE_GAMEPAD)) ||
            event.action != MotionEvent.ACTION_MOVE
        ) {
            return false
        }
        deviceId = event.deviceId
        axes.motion(
            event.x,
            event.y,
            event.getAxisValue(MotionEvent.AXIS_HAT_X),
            event.getAxisValue(MotionEvent.AXIS_HAT_Y),
        )
        val pull = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
        if (upgrade.motion(
                maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)),
            )
        ) {
            ui.controllerAction("upgradeHere")
        }
        if (trigger.motion(pull)) ui.controllerAction("buildHere")
        val primary = stick(event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RZ))
        val alternate = stick(event.getAxisValue(MotionEvent.AXIS_RX), event.getAxisValue(MotionEvent.AXIS_RY))
        right = if (primary != ZERO) primary else alternate
        route()
        return true
    }

    private fun route() {
        val left = stick(axes.x, axes.y)
        ui.padReading(axes.x, axes.y)
        val flight = ui.flying
        if (flight && left != ZERO) {
            ui.steer(left.first, ui.controls.flightY(left.second))
            steering = true
        } else {
            stopShip()
        }
        val pointer =
            when {
                right != ZERO -> right
                !flight -> left
                else -> ZERO
            }
        dx = pointer.first
        dy = ui.controls.cursorY(pointer.second)
        if (pointer == ZERO) {
            root.removeCallbacks(move)
            last = 0
        } else if (last == 0L) {
            show()
            last = SystemClock.uptimeMillis()
            root.postOnAnimation(move)
        }
    }

    fun key(event: KeyEvent): Boolean {
        val code = event.keyCode
        val direction =
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> PadAxes.LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> PadAxes.RIGHT
                KeyEvent.KEYCODE_DPAD_UP -> PadAxes.UP
                KeyEvent.KEYCODE_DPAD_DOWN -> PadAxes.DOWN
                else -> 0
            }
        if (direction != 0) {
            if (event.repeatCount == 0) {
                deviceId = event.deviceId
                axes.direction(direction, event.action == KeyEvent.ACTION_DOWN)
                route()
            }
            return true
        }
        if (!event.isFromSource(InputDevice.SOURCE_GAMEPAD) &&
            !event.isFromSource(InputDevice.SOURCE_JOYSTICK)
        ) {
            return false
        }
        if (code == KeyEvent.KEYCODE_BUTTON_L2) {
            deviceId = event.deviceId
            if (upgrade.key(event.action == KeyEvent.ACTION_DOWN)) ui.controllerAction("upgradeHere")
            return true
        }
        if (code == KeyEvent.KEYCODE_BUTTON_R2) {
            deviceId = event.deviceId
            if (trigger.key(event.action == KeyEvent.ACTION_DOWN)) ui.controllerAction("buildHere")
            return true
        }
        if (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                ui.controllerAction(if (code == KeyEvent.KEYCODE_BUTTON_L1) "previous" else "next")
            }
            return true
        }
        val button = buttons.indexOf(code)
        if (button < 0) return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return true
        deviceId = event.deviceId
        if (ui.captureButton(button)) return true
        when (ui.controls.actions[ui.controls.printedButton(button)]) {
            PadAction.SELECT -> click()
            PadAction.BACK -> ui.padBack()
            PadAction.PAUSE -> ui.controllerPause()
            PadAction.INTERACT -> ui.controllerAction("interact")
            PadAction.ARMY -> ui.controllerAction("army")
        }
        if (!ui.flying) stopShip()
        return true
    }

    private fun stopShip() {
        if (steering) ui.steer(0f, 0f)
        steering = false
    }

    fun reset() {
        stopShip()
        root.removeCallbacks(move)
        root.removeCallbacks(hide)
        trigger.reset()
        upgrade.reset()
        axes.clear()
        right = ZERO
        ui.padReading(0f, 0f)
        deviceId = -1
        hide.run()
        last = 0L
    }

    override fun onInputDeviceRemoved(id: Int) {
        if (deviceId == id) reset()
        scan()
    }

    override fun onInputDeviceAdded(id: Int) = scan()

    override fun onInputDeviceChanged(id: Int) = scan()

    fun stop() {
        reset()
        devices.unregisterInputDeviceListener(this)
    }

    private companion object {
        val ZERO = 0f to 0f
        val buttons =
            listOf(
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_BUTTON_START,
                KeyEvent.KEYCODE_BUTTON_X,
                KeyEvent.KEYCODE_BUTTON_Y,
            )
    }
}
