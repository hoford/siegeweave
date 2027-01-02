package io.github.hoford.siegeweave.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.hoford.siegeweave.net.LocalNetwork
import io.github.hoford.siegeweave.net.RoomGate
import java.net.InetSocketAddress
import java.util.UUID

/** Android owns radio permissions, device selection and text entry. RemoteCompose owns the lobby and match. */
@SuppressLint("SetTextI18n", "MissingPermission")
class ConnectionPanel(
    private val activity: Activity,
    private val connector: CoopConnector,
    private val bluetooth: (Boolean, (Int) -> Unit) -> Unit,
    private val watch: (InetSocketAddress) -> Unit,
    private val cancel: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences("coop", 0)
    private val accent = Color.parseColor("#8DE7CD")
    private val ink = Color.parseColor("#10191E")
    private val muted = Color.parseColor("#C0CED2")
    private val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    internal var pad: AndroidPad? = null
    private val scroll = ScrollView(activity).apply { addView(body) }
    private val dialog =
        object : Dialog(activity) {
            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
                pad?.motion(event) == true || super.dispatchGenericMotionEvent(event)

            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                pad?.key(event) == true || super.dispatchKeyEvent(event)

            override fun onWindowFocusChanged(hasFocus: Boolean) {
                super.onWindowFocusChanged(hasFocus)
                if (!hasFocus) pad?.reset()
            }

            override fun onStop() {
                pad?.reset()
                super.onStop()
            }
        }.apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setContentView(scroll)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setCanceledOnTouchOutside(false)
            setOnCancelListener { cancel() }
        }

    internal val padWindow get() = if (dialog.isShowing) dialog.window else null

    internal fun scrollBy(pixels: Int) = scroll.scrollBy(0, pixels)

    private var host = false
    private var generation = 0
    private var scan: PhoneScan? = null
    private var nearby: NearbyRooms? = null
    private var chosen: BluetoothDevice? = null
    private var retryLabel: TextView? = null
    private var answer: ((Boolean) -> Unit)? = null
    private var roomTitle = ""
    private var roomAddress = ""
    private var roomNote = ""
    private var watching = false
    private var wifi = false
    private var trio = false
    private var connected = 1

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun shape(color: Int) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(12).toFloat()
        }

    private fun label(
        value: String,
        size: Int = 15,
        color: Int = muted,
    ) = TextView(activity).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        setPadding(0, dp(5), 0, dp(5))
        if (size > 18) typeface = Typeface.DEFAULT_BOLD
        body.addView(this)
    }

    private fun button(
        title: String,
        primary: Boolean = false,
        parent: LinearLayout = body,
        action: () -> Unit,
    ) {
        val view =
            Button(activity).apply {
                text = title
                isAllCaps = false
                textSize = 16f
                setTextColor(if (primary) ink else Color.WHITE)
                background = shape(if (primary) accent else Color.parseColor("#273841"))
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                minHeight = dp(48)
                setPadding(dp(15), dp(11), dp(15), dp(11))
                setOnClickListener { action() }
            }
        parent.addView(view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    private fun page(title: String) {
        scroll.scrollTo(0, 0)
        body.removeAllViews()
        retryLabel = null
        body.background = shape(ink)
        body.setPadding(dp(22), dp(17), dp(22), dp(22))
        label("Siegeweave  /  " + if (host) "HOST" else if (watching) "WATCH" else "JOIN", 12, accent).apply {
            letterSpacing = 0.1f
            typeface = Typeface.DEFAULT_BOLD
        }
        label(title, 24, Color.WHITE)
        if (!dialog.isShowing) {
            dialog.show()
            dialog.window?.apply {
                val w = activity.resources.displayMetrics.widthPixels
                setLayout((w * 0.43f).toInt().coerceIn(dp(320), dp(420)).coerceAtMost(w - dp(28)), -2)
                setGravity(Gravity.START or Gravity.CENTER_VERTICAL)
                attributes = attributes.apply { x = dp(14) }
                setDimAmount(0.18f)
            }
        }
    }

    fun open(asHost: Boolean, watchOnly: Boolean = false) {
        host = asHost
        if (watchOnly && !host) {
            watching = true
            wifi()
        } else choose()
    }

    private fun reset() {
        generation++
        handler.removeCallbacksAndMessages(null)
        answer?.invoke(false)
        answer = null
        scan?.close()
        scan = null
        nearby?.close()
        nearby = null
        chosen = null
        retryLabel = null
    }

    fun close(connected: Boolean = false) {
        if (connected) chosen?.let { prefs.edit().putString("lastHost", it.address).apply() }
        reset()
        dialog.dismiss()
    }

    fun declined() = choose("The host declined or the request expired. Ask them before trying again.")

    fun failed() {
        if (!dialog.isShowing) return cancel()
        val error = if (wifi) "Check Wi-Fi and try again." else "Check Bluetooth and nearby permissions."
        choose(error)
    }

    fun verifying(waitingForThird: Boolean) {
        if (!dialog.isShowing) return
        handler.removeCallbacksAndMessages(null)
        nearby?.close()
        nearby = null
        generation++
        page(if (waitingForThird) "Waiting for player 3" else "Checking game versions")
        label(if (waitingForThird) "Stay here while the host accepts player 3." else "Checking the map data…")
        button("Cancel") { cancel() }
    }

    fun retry(count: Int) {
        if (!dialog.isShowing) return
        if (count >= 3) {
            choose("No response. Check that all phones are using the same game and connection.")
            return
        }
        retryLabel?.text = "Attempt $count of 3 failed. Retrying… Check that the host is still waiting."
    }

    private fun choose(message: String = "") {
        watching = false
        reset()
        connector.stop()
        page(if (host) "Host a game" else "Join a game")
        if (message.isNotEmpty()) label(message, 15, accent)
        label("Use the same private Wi-Fi. No pairing needed.", 14)
        if (host) {
            button("Wi-Fi   /   2 players", true) { wifi() }
            button("Wi-Fi   /   3 players", true) { wifi(true) }
        } else {
            button("Wi-Fi   /   Find a room", true) { wifi() }
            button("Watch live   /   Spectator") {
                watching = true
                wifi()
            }
        }
        button("Bluetooth   /   2 players") { radio() }
        button("Cancel") { cancel() }
    }

    private fun back() = button("Change connection") { choose() }

    private fun radio() {
        reset()
        connector.stop()
        wifi = false
        page("Bluetooth")
        label("Allow nearby devices when Android asks.")
        back()
        val token = generation
        bluetooth(host) { result ->
            if (generation == token) {
                when (result) {
                    -1 -> {
                        page("Permission needed")
                        label("Allow nearby devices in App settings, then try Bluetooth again.")
                        button("Open App settings", true) {
                            val uri = Uri.fromParts("package", activity.packageName, null)
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
                            if (intent.resolveActivity(activity.packageManager) != null) {
                                activity.startActivity(intent)
                            } else {
                                choose("Open Settings and allow nearby devices, or use Wi-Fi.")
                            }
                        }
                        button("Retry Bluetooth") { radio() }
                        back()
                    }

                    -2 -> {
                        choose("Bluetooth is off. Choose Bluetooth to try again.")
                    }

                    -3 -> {
                        choose("Bluetooth is unavailable on this phone.")
                    }

                    else -> {
                        if (host) {
                            val until = SystemClock.elapsedRealtime() + result * 1000L
                            connector.host(0) { visible(until) }
                        } else {
                            phones()
                        }
                    }
                }
            }
        }
    }

    private fun visible(until: Long) {
        page(if (trio) "$connected / 3 connected" else "Waiting for a player")
        val name = runCatching { activity.getSystemService(BluetoothManager::class.java)?.adapter?.name }.getOrNull()
        label(name ?: "This phone", 20, accent)
        val timer = label("")
        label("On the other phone, tap Join, choose Bluetooth and select this phone.")
        button("Renew visibility", true) {
            val token = generation
            bluetooth(true) { result ->
                if (token == generation) {
                    handler.removeCallbacksAndMessages(null)
                    if (result < 0) failed() else visible(SystemClock.elapsedRealtime() + result * 1000L)
                }
            }
        }
        back()

        fun update() {
            val seconds = (until - SystemClock.elapsedRealtime() + 999) / 1000
            timer.text =
                if (seconds > 0) "Visible nearby for $seconds s" else "Known phones only. Renew for new players."
            if (seconds > 0) handler.postDelayed({ update() }, 1000)
        }
        update()
    }

    private fun phones() {
        page("Choose the host")
        val status = label("Searching…")
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        body.addView(list)
        button("Scan again") { radio() }
        back()
        scan =
            PhoneScan(activity, { status.text = it }) { device, source ->
                val name = device.name?.take(42) ?: "Phone"
                button("$name   ·   $source", parent = list) {
                    reset()
                    chosen = device
                    page("Connecting")
                    label(name, 20, accent)
                    retryLabel = label("Waiting for the host…")
                    button("Choose another phone") { radio() }
                    back()
                    connector.connectDevice(device)
                }
            }
        scan?.start(prefs.getString("lastHost", null))
    }

    private fun wifi(three: Boolean = false) {
        trio = three
        connected = 1
        reset()
        connector.stop()
        wifi = true
        val network = runCatching { NearbyRooms.current(activity) }.getOrNull()
        if (network == null) {
            if (watching) {
                page("Watch live")
                label("Connect to the same private Wi-Fi as the host, then try again.", 15)
                button("Find games", true) { wifi() }
                button("Back to menu") { cancel() }
            } else choose("Connect all phones to the same private Wi-Fi network first.")
            return
        }
        if (host) {
            page("Opening room…")
            back()
            connector.openRoom(network, trio, { count ->
                connected = count
                if (answer == null) waiting()
            }, { port ->
                roomAddress = "${network.address.hostAddress}:$port"
                roomTitle = "Siegeweave $port"
                roomNote = "Choose this room on each phone, or enter this address."
                waiting()
                nearby =
                    NearbyRooms(activity, network) {
                        roomNote = "Broadcast unavailable. Enter the address on the other phone."
                        if (answer == null) waiting()
                    }.also { rooms ->
                        rooms.advertise(port, if (trio) 3 else 2) {
                            roomTitle = it
                            if (answer == null) waiting()
                        }
                    }
            }, ::approve)
        } else {
            search(network)
        }
    }

    private fun waiting() {
        page(if (trio) "$connected / 3 connected" else "Waiting for a player")
        label(roomTitle, 20, accent)
        label(roomNote)
        label(roomAddress, 20, Color.WHITE).typeface = Typeface.MONOSPACE
        back()
    }

    private fun approve(
        number: String,
        reply: (Boolean) -> Unit,
    ) {
        page(if (trio) "Accept player ${connected + 1}?" else "Check the number")
        label(number, 28, accent).typeface = Typeface.MONOSPACE
        label("Only accept if the same number appears on the other phone.")
        answer = reply

        fun respond(ok: Boolean) {
            if (answer !== reply) return
            answer = null
            reply(ok)
            waiting()
        }
        button("Accept player", true) { respond(true) }
        button("Decline") { respond(false) }
        handler.postDelayed({ respond(false) }, 28000)
    }

    private fun search(network: LocalNetwork) {
        page(if (watching) "Watch live" else "Find a room")
        if (watching) label("Choose a live match on this Wi-Fi. The host needs Wi-Fi viewers on.", 14)
        val status = label("Searching this Wi-Fi network…")
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        body.addView(list)
        label("Or enter the address on the host’s screen.", 14)
        val input =
            EditText(activity).apply {
                hint = "192.168.1.24:43210"
                setTextColor(Color.WHITE)
                setHintTextColor(muted)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                setSingleLine()
                body.addView(this)
            }
        button("Join by address") {
            val endpoint = network.parse(input.text.toString().trim())
            if (endpoint == null) input.error = "Enter the host’s local address and port" else join(endpoint)
        }
        button("Address keypad") {
            page("Enter Wi-Fi address")
            val address = label(input.text.toString(), 17, accent)
            for (keys in listOf("1234", "5678", "90.:")) {
                val row = LinearLayout(activity)
                body.addView(row)
                for (digit in keys) {
                    button(digit.toString(), parent = row) {
                        if (address.length() < 21) address.append(digit.toString())
                    }
                    row.getChildAt(row.childCount - 1).layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
            }
            button("Delete") { address.text = address.text.dropLast(1) }
            button("Join", true) {
                val endpoint = network.parse(address.text.toString().trim())
                if (endpoint == null) address.error = "Check the address and port" else join(endpoint)
            }
            button("Return to search") { wifi() }
        }
        button("Search again") { wifi() }
        back()
        nearby =
            NearbyRooms(activity, network, watching) { status.text = "Enter an address below." }.also { rooms ->
                rooms.search { entries ->
                    list.removeAllViews()
                    status.text = if (entries.isEmpty()) "Waiting for a host…" else "Choose the host’s room."
                    for ((name, endpoint) in entries) button(name.take(48), true, list) { join(endpoint) }
                }
            }
    }

    private fun join(endpoint: InetSocketAddress) {
        if (watching) {
            watch(endpoint)
            return
        }
        reset()
        val ticket = UUID.randomUUID()
        page("Confirm on the host")
        label(RoomGate.code(ticket), 28, accent).typeface = Typeface.MONOSPACE
        retryLabel = label("Ask the host to check this number and accept.")
        button("Choose another room") { wifi() }
        back()
        connector.joinRoom(endpoint, ticket)
    }
}
