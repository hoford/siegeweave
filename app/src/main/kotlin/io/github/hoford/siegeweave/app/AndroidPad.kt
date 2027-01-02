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

internal fun menuPointer(
    left: Pair<Float, Float>,
    right: Pair<Float, Float>,
    flying: Boolean,
): Pair<Float, Float> = if (flying || right.first != 0f || right.second != 0f) right else left

internal fun edgeScroll(
    y: Float,
    height: Int,
    edge: Int,
    movement: Float,
): Int =
    if ((movement < 0 && y < edge) || (movement > 0 && y > height - edge)) {
        movement.toInt()
    } else {
        0
    }

/** One step per deliberate flick, even when a stick sends repeated samples. */
internal class PowerFlick {
    private var armed = false

    fun read(x: Float): Int {
        if (kotlin.math.abs(x) < .25f) armed = true
        if (!armed || kotlin.math.abs(x) < .6f) return 0
        armed = false
        return if (x > 0f) 1 else -1
    }
}

internal class AndroidPad(
    private val activity: Activity,
    private val ui: GameUi,
) : InputManager.InputDeviceListener {
    private var window = activity.window
    private val root get() = window.decorView
    private var held = KeyEvent.KEYCODE_UNKNOWN
    private var heldDevice = -1
    private var downTime = 0L

    private fun targetWindow() {
        val target = ui.connections.padWindow ?: activity.window
        if (window === target) return
        reset()
        window = target
        x = -1f
    }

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
    private var zooming = false
    private var last = 0L
    private val hide = Runnable { root.overlay.remove(cursor) }

    private val trigger = BuildTrigger()
    private val upgrade = BuildTrigger()
    private val axes = PadAxes()
    private var right = ZERO
    private val flick = PowerFlick()
    private val otherBuild = BuildTrigger()
    private val otherFlick = PowerFlick()
    private val otherUpgrade = BuildTrigger()
    private val otherAxes = PadAxes()
    private var partnerId = -1
    private var primaryId = -1

    private fun partner(id: Int) = ui.sharedFlight && id == partnerId && id >= 0

    private fun steerPartner() {
        val (x, y) = stick(otherAxes.x, otherAxes.y)
        ui.secondMove(x, ui.controls.flightY(y))
    }

    private fun partnerButton(event: KeyEvent, direction: Int): Boolean {
        val code = event.keyCode
        val pressed = event.action == KeyEvent.ACTION_DOWN
        if (event.repeatCount != 0) return true
        when {
            direction != 0 -> {
                otherAxes.direction(direction, pressed)
                steerPartner()
            }
            code == KeyEvent.KEYCODE_BUTTON_L2 -> if (otherUpgrade.key(pressed)) ui.secondAction("upgrade")
            code == KeyEvent.KEYCODE_BUTTON_R2 -> if (otherBuild.key(pressed)) ui.secondAction("build")
            pressed -> when (code) {
                KeyEvent.KEYCODE_BUTTON_L1 -> ui.secondAction("previous")
                KeyEvent.KEYCODE_BUTTON_R1 -> ui.secondAction("next")
                KeyEvent.KEYCODE_BUTTON_THUMBL -> ui.secondAction("power")
                KeyEvent.KEYCODE_BUTTON_THUMBR -> ui.secondAction("activate")
                else -> {
                    val raw = buttons.indexOf(code)
                    if (raw < 0) return false
                    when (ui.controls.actions[ui.controls.printedButton(raw)]) {
                        PadAction.SELECT -> ui.secondAction("select")
                        PadAction.BACK -> ui.secondAction("cancel")
                        PadAction.PAUSE -> ui.controllerPause()
                        PadAction.INTERACT -> ui.secondAction("interact")
                        PadAction.ARMY -> ui.secondAction("army")
                    }
                }
            }
        }
        return true
    }

    fun listen() {
        devices.registerInputDeviceListener(this, null)
        scan()
    }

    private fun scan() {
        val pads = devices.inputDeviceIds.filter { id ->
            val d = devices.getInputDevice(id)
            d != null && !d.isVirtual &&
                (d.supportsSource(InputDevice.SOURCE_GAMEPAD) || d.supportsSource(InputDevice.SOURCE_JOYSTICK))
        }
        val connected = pads.isNotEmpty()
        if (partnerId !in pads) partnerId = -1
        if (primaryId !in pads) primaryId = -1
        if (!ui.sharedSession) {
            primaryId = if (pads.size >= 2) pads.first() else -1
            partnerId = pads.firstOrNull { it != primaryId } ?: -1
        } else {
            if (partnerId < 0) partnerId = pads.firstOrNull { it != primaryId } ?: -1
            if (primaryId < 0) primaryId = pads.firstOrNull { it != partnerId } ?: -1
        }
        ui.padConnection(connected, primaryId >= 0 && partnerId >= 0)
        if (connected && ui.onTitle && x < 0) {
            activity.window.decorView.post {
                if (activity.hasWindowFocus() && ui.onTitle && x < 0) {
                    targetWindow()
                    show()
                }
            }
        }
    }

    private fun show() {
        if (x < 0) {
            val play = window === activity.window && ui.onTitle
            x = root.width * (if (play) .14f else .5f)
            y = root.height * (if (play) .48f else .5f)
        }
        x = x.coerceIn(0f, (root.width - 1).coerceAtLeast(0).toFloat())
        y = y.coerceIn(0f, (root.height - 1).coerceAtLeast(0).toFloat())
        val cx = x.toInt()
        val cy = y.toInt()
        cursor.setBounds(cx - radius, cy - radius, cx + radius, cy + radius)
        root.overlay.add(cursor)
        root.removeCallbacks(hide)
        root.postDelayed(hide, if (ui.flying) 3500 else 12000)
    }

    private val move =
        object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val elapsed = (now - last).coerceAtMost(50)
                val distance = root.height * elapsed / 900f
                last = now
                if (zooming && ui.flying) {
                    ui.zoom(1f - dy * elapsed / 650f)
                    root.postOnAnimation(this)
                    return
                }
                x = (x + dx * distance).coerceIn(0f, root.width - 1f)
                y = (y + dy * distance).coerceIn(0f, root.height - 1f)
                if (window !== activity.window) {
                    ui.connections.scrollBy(edgeScroll(y, root.height, radius * 2, distance * dy))
                }
                show()
                if (held != KeyEvent.KEYCODE_UNKNOWN) touch(MotionEvent.ACTION_MOVE)
                if (last != 0L) root.postOnAnimation(this)
            }
        }

    private fun touch(action: Int) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            window.superDispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun select(code: Int) {
        if (held != KeyEvent.KEYCODE_UNKNOWN) return
        show()
        held = code
        heldDevice = deviceId
        downTime = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN)
    }

    private fun release(action: Int) {
        if (held == KeyEvent.KEYCODE_UNKNOWN) return
        held = KeyEvent.KEYCODE_UNKNOWN
        touch(action)
    }

    fun motion(event: MotionEvent): Boolean {
        if ((!event.isFromSource(InputDevice.SOURCE_JOYSTICK) && !event.isFromSource(InputDevice.SOURCE_GAMEPAD)) ||
            event.action != MotionEvent.ACTION_MOVE
        ) {
            return false
        }
        if (ui.watchingMatch) return true
        if (ui.sharedFlight && event.deviceId != primaryId && !partner(event.deviceId)) return true
        if (partner(event.deviceId)) {
            otherAxes.motion(event.x, event.y, event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y))
            steerPartner()
            val primary = event.getAxisValue(MotionEvent.AXIS_Z)
            val horizontal = if (primary != 0f) primary else event.getAxisValue(MotionEvent.AXIS_RX)
            when (otherFlick.read(horizontal)) {
                -1 -> ui.secondAction("flickLeft")
                1 -> ui.secondAction("flickRight")
            }
            if (otherBuild.motion(maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS)))) {
                ui.secondAction("build")
            }
            if (otherUpgrade.motion(maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)))) {
                ui.secondAction("upgrade")
            }
            return true
        }
        targetWindow()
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
        val step = flick.read(right.first)
        if (ui.dualFlight && step != 0) ui.controllerAction(if (step < 0) "flickLeft" else "flickRight")
        else if (ui.choosingPower && step != 0) ui.cyclePower(step)
        val pointer = if (ui.choosingPower || ui.dualFlight) ZERO else menuPointer(left, right, flight)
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
        targetWindow()
        val code = event.keyCode
        if (held != KeyEvent.KEYCODE_UNKNOWN && code == held && event.deviceId == heldDevice) {
            if (event.action == KeyEvent.ACTION_UP) {
                release(if (event.isCanceled) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP)
                if (!ui.flying) {
                    stopShip()
                } else {
                    root.removeCallbacks(hide)
                    root.postDelayed(hide, 3500)
                }
            }
            return true
        }
        val down = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        if (ui.watchingMatch) {
            val raw = buttons.indexOf(code)
            val action = if (raw >= 0) ui.controls.actions[ui.controls.printedButton(raw)] else null
            val move = when {
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP -> -1
                code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN -> 1
                code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || action == PadAction.SELECT -> 0
                action == PadAction.BACK || code == KeyEvent.KEYCODE_BUTTON_THUMBL -> 2
                else -> return false
            }
            if (down) ui.viewerKey(move)
            return true
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER) {
            if (down) {
                deviceId = event.deviceId
                select(code)
            }
            return true
        }
        val direction =
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> PadAxes.LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> PadAxes.RIGHT
                KeyEvent.KEYCODE_DPAD_UP -> PadAxes.UP
                KeyEvent.KEYCODE_DPAD_DOWN -> PadAxes.DOWN
                else -> 0
            }
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT && ui.sharedSession &&
            (event.deviceId == primaryId || event.deviceId == partnerId)
        ) {
            ui.holdMap(if (event.deviceId == partnerId) 1 else 0, ui.sharedFlight && event.action == KeyEvent.ACTION_DOWN)
            return true
        }
        if (partner(event.deviceId)) return partnerButton(event, direction)
        if (ui.sharedFlight && event.deviceId != primaryId && event.isFromSource(InputDevice.SOURCE_GAMEPAD)) return true
        if (ui.dualFlight && event.deviceId == primaryId) {
            val raw = buttons.indexOf(code)
            if (raw >= 0) {
                if (down) when (ui.controls.actions[ui.controls.printedButton(raw)]) {
                    PadAction.SELECT -> ui.controllerAction("select")
                    PadAction.BACK -> ui.controllerAction("cancel")
                    PadAction.PAUSE -> ui.controllerPause()
                    PadAction.INTERACT -> ui.controllerAction("interact")
                    PadAction.ARMY -> ui.controllerAction("army")
                }
                return true
            }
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
        if (code == KeyEvent.KEYCODE_BUTTON_SELECT && (ui.flying || zooming)) {
            deviceId = event.deviceId
            zooming = event.action == KeyEvent.ACTION_DOWN
            return true
        }
        if (code == KeyEvent.KEYCODE_BUTTON_THUMBL || code == KeyEvent.KEYCODE_BUTTON_THUMBR) {
            if (down) {
                deviceId = event.deviceId
                val left = code == KeyEvent.KEYCODE_BUTTON_THUMBL
                when {
                    ui.flying -> {
                        ui.powerKey(left)
                        if (ui.choosingPower) {
                            route()
                            hide.run()
                        }
                    }
                    left -> ui.padBack()
                    else -> select(code)
                }
            }
            return true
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
                val previous = code == KeyEvent.KEYCODE_BUTTON_L1
                if (ui.choosingPower) ui.cyclePower(if (previous) -1 else 1)
                else ui.controllerAction(if (previous) "previous" else "next")
            }
            return true
        }
        val button = buttons.indexOf(code)
        if (button < 0) return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return true
        deviceId = event.deviceId
        if (ui.captureButton(button)) return true
        when (ui.controls.actions[ui.controls.printedButton(button)]) {
            PadAction.SELECT -> if (ui.choosingPower) ui.powerKey(false) else select(code)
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
        release(MotionEvent.ACTION_CANCEL)
        stopShip()
        root.removeCallbacks(move)
        root.removeCallbacks(hide)
        zooming = false
        if (ui.sharedSession) {
            ui.holdMap(0, false)
            ui.holdMap(1, false)
            ui.secondMove(0f, 0f)
        }
        otherAxes.clear()
        otherBuild.reset()
        otherUpgrade.reset()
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
        if (deviceId == id || partnerId == id || primaryId == id) reset()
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
