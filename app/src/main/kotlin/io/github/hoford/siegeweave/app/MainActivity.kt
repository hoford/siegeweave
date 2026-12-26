package io.github.hoford.siegeweave.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.window.OnBackInvokedDispatcher
import com.badlogic.gdx.backends.android.AndroidApplication
import com.badlogic.gdx.backends.android.AndroidApplicationConfiguration
import io.github.hoford.siegeweave.content.ContentLoader
import io.github.hoford.siegeweave.net.LocalIdentity
import io.github.hoford.siegeweave.render.CharacterStage
import io.github.hoford.siegeweave.render.Insets
import io.github.hoford.siegeweave.sim.StructureKind
import io.github.hoford.siegeweave.uirc.CharacterLayer
import io.github.hoford.siegeweave.uirc.RcDocuments
import io.github.hoford.siegeweave.uirc.SpriteBaker

/**
 * Hosts the libGDX view (the battlefield) with the RemoteCompose panels laid over it.
 *
 * For demos and performance runs, intent extras can skip the menus:
 * `adb shell am start -n io.github.hoford.siegeweave/.app.MainActivity --ei mission 4 --es difficulty hard --ez autoplay true --ei speed 2`
 *
 * Two-phone play can be started the same way: `--es coop host` or `--es coop join`, over Bluetooth, or over TCP
 * in a debug build with `--ei tcp 47000` (and `--es tcpHost 10.0.2.2` for a joiner that is not on the host's
 * loopback). With `--ez autoplay true` the phone readies up by itself and a bot plays its seat.
 */
class MainActivity : AndroidApplication() {
    private lateinit var ui: GameUi
    private lateinit var pads: AndroidPad

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val config = AndroidApplicationConfiguration()
        config.useImmersiveMode = true
        config.useAccelerometer = false
        config.useCompass = false
        val options =
            LaunchOptions(
                mission = intent.getIntExtra("mission", 0),
                unlockAll = intent.getBooleanExtra("unlock", false),
                difficulty = intent.getStringExtra("difficulty") ?: "normal",
                autoplay = intent.getBooleanExtra("autoplay", false),
                speed = intent.getIntExtra("speed", 1),
                coop = intent.getStringExtra("coop").orEmpty(),
                tcpPort =
                    if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE !=
                        0
                    ) {
                        intent.getIntExtra("tcp", 0)
                    } else {
                        0
                    },
                tcpHost = intent.getStringExtra("tcpHost") ?: "127.0.0.1",
            )
        val content = ContentLoader.load()
        val docs = RcDocuments(this)
        val density = resources.displayMetrics.density
        val matchInsets =
            Insets(top = docs.layout.topBar * density, bottom = (docs.layout.bottomBar + BOTTOM_GAP) * density)
        val previewInsets = Insets(top = 46f * density, left = docs.layout.sideCard * density)
        ui = GameUi(this, content, docs, getSharedPreferences("settings", MODE_PRIVATE), ::withBluetooth)
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        // Cores, ships and minerals are live RemoteCompose documents over the map. Structures and units are
        // documents too, drawn once here into a sheet the map can stamp out by the hundred.
        val stage = CharacterStage()
        ui.characters = CharacterLayer(this, stage, CharacterStage.DOCUMENTS.map(::art))
        val catalog = content.catalog
        val before = System.nanoTime()
        val sprites =
            SpriteBaker(this, ::art).bake(
                catalog.structures.map { it.id },
                catalog.structures
                    .filter { it.kind == StructureKind.TURRET }
                    .mapTo(HashSet()) { it.id },
                catalog.units.map { it.id },
            )
        Log.i("Siegeweave", "sprites: ${sprites.layout.cells} baked in ${(System.nanoTime() - before) / 1_000_000} ms")
        // Ore state and payouts changed. Require matching simulation versions.
        val identity =
            LocalIdentity(
                version,
                content.hash,
                Build.MODEL.orEmpty(),
            )
        val game = SiegeweaveGame(content, matchInsets, previewInsets, sprites, ui, identity, stage)
        ui.game = game
        initialize(game, config)
        ui.attach()
        ui.start(options)
        pads = AndroidPad(this, ui)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                if (!ui.back()) finish()
            }
        }
    }

    private fun art(name: String): ByteArray = assets.open("art/$name.rc").use { it.readBytes() }

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean =
        (::pads.isInitialized && pads.motion(event)) || super.dispatchGenericMotionEvent(event)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && ::pads.isInitialized) pads.reset()
    }

    override fun onResume() {
        super.onResume()
        if (::pads.isInitialized) pads.listen()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::pads.isInitialized && pads.key(event)) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            if (event.action == KeyEvent.ACTION_UP && !ui.back()) finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        pads.stop()
        ui.onHostPause()
        super.onPause()
    }

    override fun onDestroy() {
        ui.onHostDestroy()
        super.onDestroy()
    }

    // ---- Getting Bluetooth ready --------------------------------------------------------------------------

    private var bluetoothHost = false
    private var bluetoothThen: ((Int) -> Unit)? = null

    /**
     * Asks for what Bluetooth play needs, one system dialog at a time: the permissions, Bluetooth switched on
     * and, for the host, 120 seconds of being discoverable. Returns visibility seconds, zero for paired-only, or a negative error code.
     */
    private fun withBluetooth(
        host: Boolean,
        then: (Int) -> Unit,
    ) {
        bluetoothHost = host
        bluetoothThen = then
        val missing = bluetoothPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            requestPermissions(
                missing.toTypedArray(),
                REQUEST_PERMISSIONS,
            )
        } else {
            switchBluetoothOn()
        }
    }

    private fun bluetoothPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                if (bluetoothHost) Manifest.permission.BLUETOOTH_ADVERTISE else Manifest.permission.BLUETOOTH_SCAN,
            )
        } else {
            if (bluetoothHost) emptyList() else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return
        val granted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        if (granted) switchBluetoothOn() else bluetoothReady(-1)
    }

    // The permissions were checked in withBluetooth, which is the only way here.
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION") // AndroidApplication is a plain Activity; it has no activity-result registry.
    private fun switchBluetoothOn() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        when {
            adapter == null -> bluetoothReady(-3)
            !adapter.isEnabled -> requestRadio(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQUEST_ENABLE)
            else -> becomeDiscoverable()
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun becomeDiscoverable() {
        if (!bluetoothHost) {
            bluetoothReady(0)
            return
        }
        val ask = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
        ask.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
        requestRadio(ask, REQUEST_DISCOVERABLE)
    }

    @Suppress("DEPRECATION")
    private fun requestRadio(
        intent: Intent,
        request: Int,
    ) {
        try {
            startActivityForResult(intent, request)
        } catch (_: android.content.ActivityNotFoundException) {
            bluetoothReady(if (request == REQUEST_DISCOVERABLE) 0 else -3)
        } catch (_: SecurityException) {
            bluetoothReady(-1)
        }
    }

    @Deprecated("Deprecated in Activity; see switchBluetoothOn")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_ENABLE -> if (resultCode == RESULT_OK) becomeDiscoverable() else bluetoothReady(-2)

            // A host that refuses to be discoverable can still be found by phones it has paired with before.
            REQUEST_DISCOVERABLE -> bluetoothReady(resultCode.coerceAtLeast(0))
        }
    }

    private fun bluetoothReady(ok: Int) {
        val then = bluetoothThen
        bluetoothThen = null
        then?.invoke(ok)
    }

    private companion object {
        /** Space under and over the bottom panel, in dp. */
        const val BOTTOM_GAP = 12
        const val REQUEST_PERMISSIONS = 1
        const val REQUEST_ENABLE = 2
        const val REQUEST_DISCOVERABLE = 3
        const val DISCOVERABLE_SECONDS = 120
    }
}
