package io.github.hoford.siegeweave.app

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import com.badlogic.gdx.Gdx
import io.github.hoford.siegeweave.content.GameContent
import io.github.hoford.siegeweave.net.CoopLink
import io.github.hoford.siegeweave.net.Protocol
import io.github.hoford.siegeweave.uirc.CharacterLayer
import io.github.hoford.siegeweave.uirc.ContextAction
import io.github.hoford.siegeweave.uirc.RcDocuments
import io.github.hoford.siegeweave.uirc.RcPanel

/**
 * The RemoteCompose half of the app: every screen and every control except the map itself. It owns the
 * panels laid over the libGDX view, the flow between screens (missions, briefing, lobby, match, with
 * pause, settings and results on top) and the settings.
 *
 * Panels are separate views with fixed bounds, so the hit regions are plain: a touch inside a panel belongs to
 * its document, and anything else falls through to the map underneath.
 *
 * Two-phone play adds a connecting screen, a shared lobby and a few covers (reconnecting, why it ended). The
 * link itself is the game's; this class starts the [CoopConnector] that finds the other phone and shows what
 * the game reports in each [CoopFrame].
 *
 * Runs on the UI thread. It reaches the game with `Gdx.app.postRunnable`, and the game answers through
 * [show], which hops back to the UI thread.
 */
class GameUi(
    private val activity: Activity,
    private val content: GameContent,
    private val docs: RcDocuments,
    private val prefs: SharedPreferences,
    /** Gets Bluetooth ready (permissions, switched on, discoverable for a host), then reports whether it is. */
    private val withBluetooth: (host: Boolean, then: (Int) -> Unit) -> Unit,
) : MatchFrameSink {
    private enum class Screen { TITLE, MISSIONS, BRIEFING, MATCH, COOP_CONNECT, COOP_LOBBY }

    private val main = Handler(Looper.getMainLooper())
    private val density = activity.resources.displayMetrics.density
    private val layout = docs.layout
    private val root = FrameLayout(activity)

    /** Cores, ships and minerals as RemoteCompose documents; set before [attach]. */
    var characters: CharacterLayer? = null

    // Added bottom-most first: the full-screen panels cover everything else.
    private val hud = panel(MATCH, layout.topBar, Gravity.TOP)

    /** The build palette, the card of what is selected, or the army: one at a time. */
    private val bottom =
        panel(layout.cardWidth, layout.bottomBar, Gravity.BOTTOM or Gravity.END, bottom = EDGE, end = EDGE)
    private val launch =
        panel(
            layout.actionWidth,
            layout.actionHeight,
            Gravity.BOTTOM or Gravity.END,
            bottom = layout.bottomBar + 2 * EDGE,
            end = EDGE,
        )

    /** Context action beside the build shortcut. */
    private val context =
        panel(
            layout.actionWidth,
            layout.actionHeight,
            Gravity.BOTTOM or Gravity.END,
            bottom = layout.bottomBar + layout.actionHeight + 3 * EDGE,
            end = EDGE,
        )
    private val buildShortcut =
        panel(
            layout.actionWidth,
            layout.actionHeight,
            Gravity.BOTTOM or Gravity.END,
            bottom = layout.bottomBar + layout.actionHeight + 3 * EDGE,
            end = layout.actionWidth + 2 * EDGE,
        )
    private val hint =
        panel(
            layout.hintWidth,
            layout.hintHeight,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            top = layout.topBar + 8,
            // Leave a clear corner for the 120 dp minimap even on a 16:9 phone.
            end = (134 - (activity.resources.configuration.screenWidthDp - layout.hintWidth) / 2).coerceIn(0, 68),
        )
    private val net =
        panel(layout.netWidth, layout.netHeight, Gravity.TOP or Gravity.START, top = layout.topBar + 8, start = 8)
    private val side = panel(layout.sideCard, MATCH, Gravity.START)

    /** Decorative artwork only. Menus, buttons and their actions stay in RemoteCompose. */
    private val scene =
        ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            root.addView(this, FrameLayout.LayoutParams(MATCH, MATCH))
        }
    private val planner = panel(MATCH, 44, Gravity.TOP, start = layout.sideCard)
    private val full = panel(MATCH, MATCH, Gravity.TOP)

    /** The game. Set once, before [start]. */
    lateinit var game: SiegeweaveGame

    private var screen = Screen.TITLE

    private var mission = 1
    private var difficulty = "normal"
    private var paused = false
    private var guide: String? = null
    private var settingsOpen = false
    private var controllerOpen = false
    private var selectedButton: Int? = null
    private var calibrating = false
    private var lastButton = -1

    fun captureButton(raw: Int): Boolean {
        if (!controllerOpen) return false
        if (calibrating) {
            if (raw in 3..4) {
                saveControls(controls.copy(reverseXY = raw == 4))
                calibrating = false
            } else if (controls.actions[controls.printedButton(raw)] == PadAction.BACK) {
                calibrating = false
            }
            lastButton = controls.printedButton(raw)
            refresh()
            return true
        }
        lastButton = controls.printedButton(raw)
        for (i in controls.actions.indices) full.set("last_$i", i == lastButton)
        full.set("idle", false)
        return false
    }

    internal var controls = ControllerSettings.decode(prefs.getString("controller", null))
        private set

    private fun saveControls(value: ControllerSettings) {
        controls = value
        lastButton = -1
        calibrating = false
        updateShortcuts()
        prefs.edit().putString("controller", value.encode()).apply()
        selectedButton = null
    }

    private var result: String? = null
    private var matchId = 0
    private var autoplay = false
    private var speed = 1
    private var progress = loadProgress(unlockAll = false)

    // Two-phone play.
    private val connector: CoopConnector =
        CoopConnector(
            activity.applicationContext,
            onTransport = { link ->
                verifyingConnection()
                game { attachTransport(link) }
            },
            onTried = ::retryConnection,
            onFailed = ::connectionFailed,
            onDeclined = ::connectionDeclined,
        )
    private val connections: ConnectionPanel = ConnectionPanel(activity, connector, withBluetooth) { endCoop() }

    private fun retryConnection(count: Int) {
        tried = count
        connections.retry(count)
    }

    private fun verifyingConnection() = connections.verifying()

    private fun connectionDeclined() = connections.declined()

    private fun connectionFailed() = connections.failed()

    private var coopActive = false
    private var coopHost = false
    private var coop: CoopFrame? = null
    private var meReady = false
    private var previewed = 0
    private var tried = 0
        set(value) {
            field = value
            if (full.documentName == "connect_join") full.set("tried", value.toFloat())
        }

    /** The id of a `notice_` document to show over everything, or null. */
    private var notice: String? = null

    /** Lays the panels over the activity's content. Call once the libGDX view is in place. */
    fun attach() {
        // Under every panel, over the battlefield.
        characters?.let { root.addView(it, 0, FrameLayout.LayoutParams(MATCH, MATCH)) }
        activity.addContentView(root, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    /** Opens the level select, or goes straight into a match if [options] names a level. */
    fun start(options: LaunchOptions) {
        applySettings()
        if (options.unlockAll) {
            progress = loadProgress(unlockAll = true)
        }
        if (content.difficulties.any { it.id == options.difficulty }) difficulty = options.difficulty
        if (options.coop == "host" || options.coop == "join") {
            if (options.mission in 1..content.missions.size) mission = options.mission
            autoplay = options.autoplay
            startCoop(options.coop == "host", options.tcpPort, options.tcpHost)
        } else if (options.mission in 1..content.missions.size) {
            mission = options.mission
            autoplay = options.autoplay
            speed = options.speed
            startMatch()
        } else {
            showTitle()
        }
    }

    private fun loadProgress(unlockAll: Boolean) =
        Progress(content.missions.size, prefs.getString(Progress.KEY, null), unlockAll)

    // ---- Screen flow --------------------------------------------------------------------------------------

    private fun showTitle() {
        screen = Screen.TITLE
        clearMatch()
        game { showBackdrop() }
        refresh()
    }

    private fun showMissions() {
        screen = Screen.MISSIONS
        clearMatch()
        game { showBackdrop() }
        refresh()
    }

    private fun showBriefing(number: Int) {
        mission = number
        screen = Screen.BRIEFING
        clearMatch()
        game { preview(number) }
        refresh()
    }

    private fun startMatch() {
        screen = Screen.MATCH
        clearMatch()
        val request = MatchRequest(++matchId, mission, difficulty, autoplay, speed)
        game { startMatch(request) }
        refresh()
    }

    // ---- Two-phone play -----------------------------------------------------------------------------------

    private fun startCoop(
        host: Boolean,
        tcpPort: Int = 0,
        tcpHost: String = "",
    ) {
        coopActive = true
        coopHost = host
        coop = null
        meReady = false
        previewed = 0
        tried = 0
        screen = Screen.COOP_CONNECT
        clearMatch()
        val auto = autoplay
        val selectedMap = mission
        val selectedDifficulty = difficulty
        game {
            showBackdrop()
            startCoop(host, auto)
            // Seed the very first lobby message before a guest connects.
            if (host) setLobby(selectedMap, selectedDifficulty, false)
        }
        refresh()
        if (tcpPort > 0) {
            if (host) connector.host(tcpPort) else connector.join(tcpPort, tcpHost)
        } else {
            connections.open(host)
        }
    }

    /** Leaves two-phone play and returns to the level select, with [why] as a notice if it was not the player's choice. */
    private fun endCoop(why: String? = null) {
        if (!coopActive) return
        coopActive = false
        coop = null
        autoplay = false
        connections.close()
        connector.stop()
        game { leaveCoop() }
        notice = why
        showTitle()
    }

    override fun coop(frame: CoopFrame) {
        main.post { applyCoop(frame) }
    }

    private fun applyCoop(frame: CoopFrame) {
        if (!coopActive) return
        coop = frame
        when (frame.stage) {
            CoopLink.Stage.CLOSED -> {
                endCoop(
                    when (frame.closeReason) {
                        Protocol.BYE_LEFT -> "left"
                        Protocol.BYE_PROTOCOL_MISMATCH -> "protocol"
                        Protocol.BYE_APP_MISMATCH -> "app"
                        Protocol.BYE_CONTENT_MISMATCH -> "content"
                        SiegeweaveGame.CLOSED_LOST -> "lost"
                        else -> "error"
                    },
                )
                return
            }

            CoopLink.Stage.WAITING, CoopLink.Stage.HANDSHAKE -> {
                screen = Screen.COOP_CONNECT
            }

            CoopLink.Stage.LOBBY -> {
                if (screen != Screen.COOP_LOBBY) {
                    connections.close(connected = true)
                    screen = Screen.COOP_LOBBY
                    clearMatch()
                    previewed = 0
                    // A demo run readies up by itself.
                    meReady = autoplay
                }
                if (!coopHost) {
                    mission = frame.mission
                    difficulty = frame.difficulty
                }
                showLobbyMission()
            }

            CoopLink.Stage.MATCH -> {
                if (screen != Screen.MATCH || frame.matchId != matchId) {
                    if (frame.matchId == 0) return
                    screen = Screen.MATCH
                    clearMatch()
                    matchId = frame.matchId
                    mission = frame.mission
                    difficulty = frame.difficulty
                }
                paused = frame.paused
                if (!paused) guide = null
            }
        }
        refresh()
    }

    /** Shows the lobby's mission on the map and tells the game this phone's choices. */
    private fun showLobbyMission() {
        if (mission !in 1..content.missions.size) return
        if (mission != previewed) {
            previewed = mission
            val number = mission
            game { preview(number) }
        }
        val m = mission
        val d = difficulty
        val r = meReady
        game { setLobby(m, d, r) }
    }

    private fun coopLobbyAction(
        name: String,
        value: String?,
    ) {
        when (name) {
            "mission_prev", "mission_next" -> {
                if (!coopHost) return
                // The campaign is the host's: only missions the host has opened can be played together.
                mission = (mission + if (name == "mission_next") 1 else -1).coerceIn(1, progress.highestUnlocked)
            }

            "difficulty" -> {
                if (coopHost && content.difficulties.any { it.id == value }) difficulty = value.orEmpty()
            }

            "ready_toggle" -> {
                meReady = !meReady
            }

            else -> {
                return
            }
        }
        showLobbyMission()
        refresh()
    }

    /** Stops looking for the other phone when the activity goes away. */
    fun onHostDestroy() {
        connections.close()
        connector.stop()
    }

    private fun clearMatch() {
        paused = false
        result = null
        hint.visibility = View.GONE
        context.visibility = View.GONE
        buildShortcut.visibility = View.GONE
        guide = null
    }

    private var padDetected = false
    private var axisX = 0f
    private var axisY = 0f

    fun padConnection(connected: Boolean) {
        padDetected = connected
        updateShortcuts()
        updatePadDisplay()
    }

    private fun updateShortcuts() {
        for (i in controls.actions.indices) {
            if (launch.documentName == "army") {
                launch.set(
                    "key_$i",
                    padDetected && controls.actions[i] == PadAction.ARMY,
                )
            }
            if (buildShortcut.documentName ==
                "build"
            ) {
                buildShortcut.set("key_$i", padDetected && i == 0)
            }
        }
    }

    private fun updatePadDisplay() {
        if (full.documentName != "settings") return
        full.set("pad", padDetected)
        full.set("axisX", axisX * 100f)
        full.set("axisY", axisY * 100f)
    }

    fun padReading(
        x: Float,
        y: Float,
    ) {
        axisX = x
        axisY = y
        updatePadDisplay()
    }

    val flying: Boolean
        get() = screen == Screen.MATCH && !paused && result == null && !settingsOpen && guide == null && notice == null

    fun steer(
        x: Float,
        y: Float,
    ) = game { padMove(x, y) }

    fun controllerAction(action: String) {
        if (flying) game { padAction(action) }
    }

    fun padBack() {
        if (flying &&
            (
                buildShortcut.visibility == View.VISIBLE || bottom.documentName.startsWith("army") ||
                    bottom.documentName.startsWith("card_")
            )
        ) {
            controllerAction("cancel")
        } else {
            back()
        }
    }

    fun controllerPause() {
        if (screen == Screen.MATCH && !settingsOpen && notice == null && result == null && guide == null) {
            setPaused(!paused)
            refresh()
        }
    }

    private fun setPaused(value: Boolean) {
        if (screen != Screen.MATCH || result != null) return
        // In co-op the pause is shared, and the game's next frame confirms it.
        paused = value
        game { setPaused(value) }
    }

    /** Pauses a running match when the app goes to the background. */
    fun onHostPause() {
        setPaused(true)
        refresh()
    }

    /** The system back gesture. Returns false when there is nothing left to go back from. */
    fun back(): Boolean {
        when {
            notice != null -> {
                notice = null
            }

            controllerOpen -> {
                if (!calibrating && selectedButton == null) controllerOpen = false
                calibrating = false
                selectedButton = null
            }

            guide != null -> {
                guide = null
            }

            settingsOpen -> {
                settingsOpen = false
            }

            screen == Screen.COOP_CONNECT || screen == Screen.COOP_LOBBY -> {
                return true.also { endCoop() }
            }

            coopActive && result != null -> {
                return true.also { endCoop() }
            }

            screen == Screen.BRIEFING -> {
                return true.also { showMissions() }
            }

            screen == Screen.MATCH && result != null -> {
                return true.also { showMissions() }
            }

            screen == Screen.MATCH -> {
                setPaused(!paused)
            }

            screen == Screen.MISSIONS -> {
                return true.also { showTitle() }
            }

            else -> {
                return false
            }
        }
        refresh()
        return true
    }

    private fun onAction(
        name: String,
        value: String?,
    ) {
        if (notice != null) {
            if (name == "ok") {
                notice = null
                refresh()
            }
            return
        }
        if ((name == "undo_plan" || name == "clear_plan") &&
            (screen == Screen.BRIEFING || screen == Screen.COOP_LOBBY)
        ) {
            game { editPlan(name == "clear_plan") }
            return
        }
        if (coopActive && !settingsOpen) {
            when {
                name == "leave" || name == "quit" -> {
                    endCoop()
                    return
                }

                screen == Screen.COOP_LOBBY -> {
                    coopLobbyAction(name, value)
                    return
                }

                // The host ends the match for both; they meet again in the lobby.
                name == "retry" || name == "next" -> {
                    if (coopHost) {
                        if (name == "next" && mission < content.missions.size) mission++
                        game { coopToLobby() }
                    }
                    return
                }

                name == "speed" || name == "start" || name == "mission" -> {
                    return
                }
            }
        }
        when (name) {
            "host", "join" -> {
                if (screen == Screen.TITLE) startCoop(name == "host")
                return
            }

            "mission" -> {
                val number = value?.toIntOrNull() ?: return
                if (progress.unlocked(number)) showBriefing(number)
                return
            }

            "play" -> {
                showMissions()
                return
            }

            "guide" -> {
                if (value in listOf("units", "structures", "controls")) guide = "guide_$value"
            }

            "settings" -> {
                settingsOpen = true
            }

            "controller" -> {
                controllerOpen = true
                lastButton = -1
            }

            "calibrate" -> {
                selectedButton = null
                calibrating = !calibrating
                lastButton = -1
            }

            "map_button" -> {
                calibrating = false
                val index = value?.toIntOrNull()?.takeIf { it in controls.actions.indices } ?: return
                val first = selectedButton
                if (first == null) selectedButton = index else saveControls(controls.swap(first, index))
            }

            "invert_flight" -> {
                saveControls(controls.copy(invertFlight = !controls.invertFlight))
            }

            "invert_cursor" -> {
                saveControls(controls.copy(invertCursor = !controls.invertCursor))
            }

            "reset_controller" -> {
                saveControls(ControllerSettings())
            }

            "toggle" -> {
                val key = value ?: return
                if (key in docs.settings) prefs.edit().putBoolean(key, !setting(key)).apply()
                applySettings()
            }

            "back" -> {
                back()
                return
            }

            "difficulty" -> {
                if (content.difficulties.any { it.id == value }) difficulty = value.orEmpty()
            }

            "start", "retry" -> {
                autoplay = false
                startMatch()
                return
            }

            "pause" -> {
                setPaused(true)
            }

            "resume" -> {
                setPaused(false)
            }

            "quit" -> {
                showMissions()
                return
            }

            "next" -> {
                if (mission < content.missions.size) showBriefing(mission + 1)
                return
            }

            "speed" -> {
                game { cycleSpeed() }
            }

            else -> {
                if (screen == Screen.MATCH && !paused) game { matchAction(name, value) }
            }
        }
        refresh()
    }

    /** Puts the right documents on the right panels for the current state, and sets the menu variables. */
    private fun refresh() {
        val inMatch = screen == Screen.MATCH
        // Watching a swarm can go a long time without a touch. In co-op a sleeping phone would drop the link,
        // so it stays awake from connecting to leaving. A paused or finished solo match may sleep.
        root.keepScreenOn = coopActive || (inMatch && !paused && result == null)
        visible(hud, inMatch)
        visible(launch, inMatch && result == null)
        if (!inMatch) visible(bottom, false)
        if (inMatch) {
            docs.show(hud, "hud")
            docs.show(launch, "army")
            updateShortcuts()
        }
        val artwork =
            when (screen) {
                Screen.TITLE -> R.drawable.forge_horizon
                Screen.MISSIONS -> R.drawable.forge_valley
                else -> 0
            }
        visible(scene, artwork != 0)
        if (scene.tag != artwork) {
            scene.setImageResource(artwork)
            scene.foreground =
                if (screen == Screen.TITLE && activity.resources.configuration.screenWidthDp < 760) {
                    GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(0x44051225, 0x99051225.toInt(), 0x00051225, 0x00051225),
                    )
                } else {
                    null
                }
            scene.tag = artwork
        }

        val frame = coop
        val showNet = inMatch && coopActive && setting("net")
        visible(net, showNet)
        if (showNet) {
            docs.show(net, "net_stats")
            if (frame != null) SiegeweaveGame.NET_STATS.forEachIndexed { i, name -> net.set(name, frame.stats[i]) }
        }

        val card =
            when (screen) {
                Screen.BRIEFING -> RcDocuments.missionDocument("briefing", mission)
                Screen.COOP_LOBBY -> "lobby_coop"
                else -> null
            }
        visible(planner, card != null)
        if (card != null) docs.show(planner, if (screen == Screen.COOP_LOBBY) "plan_duo" else "plan_solo")
        visible(side, card != null)
        if (card != null) {
            docs.show(side, card)
            for (d in content.difficulties) side.set("difficulty_${d.id}", d.id == difficulty)
        }
        if (screen == Screen.COOP_LOBBY) {
            side.set("guest", !coopHost)
            side.set("mission", mission.toFloat())
            for (n in 1..content.missions.size) side.set("is_$n", n == mission)
            side.set("meReady", meReady)
            side.set("partnerReady", frame?.partnerReady == true)
            side.set("rtt", (frame?.stats?.get(0) ?: -1f).coerceAtLeast(0f))
        }

        val cover =
            when {
                notice != null -> "notice_$notice"
                controllerOpen -> "controller"
                settingsOpen -> "settings"
                screen == Screen.COOP_CONNECT -> if (coopHost) "connect_host" else "connect_join"
                inMatch && coopActive && frame != null && !frame.linked && result == null -> "reconnect"
                inMatch && result != null -> result
                guide != null -> guide
                inMatch && paused -> "pause"
                screen == Screen.MISSIONS -> "missions"
                screen == Screen.TITLE -> "title"
                else -> null
            }
        visible(full, cover != null)
        if (cover != null) docs.show(full, cover)
        when (cover) {
            "controller" -> {
                full.set("mapping", selectedButton != null)
                full.set("calibrating", calibrating)
                full.set("normal", !calibrating && selectedButton == null)
                full.set("idle", lastButton == -1)
                full.set("reversed", controls.reverseXY)
                full.set("invert_flight", controls.invertFlight)
                full.set("invert_cursor", controls.invertCursor)
                controls.actions.forEachIndexed { index, action ->
                    full.set("selected_$index", selectedButton == index)
                    full.set("last_$index", lastButton == index)
                    for (choice in PadAction.entries) {
                        full.set("button_${index}_${choice.name}", action == choice)
                    }
                }
            }

            "settings" -> {
                updatePadDisplay()
                for (key in docs.settings) full.set("set_$key", setting(key))
            }

            "pause" -> {
                full.set("leader", !coopActive || coopHost)
            }

            "connect_join" -> {
                full.set("tried", tried.toFloat())
            }

            "reconnect" -> {
                full.set("reconnectSecs", (frame?.reconnectSecs ?: 0).toFloat())
            }

            "missions" -> {
                for (n in 1..content.missions.size) {
                    full.set("won_$n", progress.won(n).toFloat())
                    full.set("lock_$n", !progress.unlocked(n))
                }
            }
        }
    }

    // ---- Match frames from the game -----------------------------------------------------------------------

    override fun show(frame: MatchFrame) {
        main.post { apply(frame) }
    }

    private fun apply(frame: MatchFrame) {
        if (screen != Screen.MATCH || frame.matchId != matchId) return
        showBottom(frame)
        val contextual = frame.context != ContextAction.NONE && frame.context != ContextAction.BUILD
        visible(context, contextual)
        if (contextual) docs.show(context, frame.context.id)
        visible(buildShortcut, frame.building)
        if (frame.building && buildShortcut.documentName != "build") {
            docs.show(buildShortcut, "build")
            updateShortcuts()
        }
        // Some refusals cannot be caused by a player and have no words.
        val pad = padDetected || frame.values[frame.names.indexOf("padActive")] > 0f
        val words =
            when {
                frame.hint.isNotEmpty() || !pad -> "hint_${frame.hint}"
                frame.values[frame.names.indexOf("deployMode")] > 0f -> "pad_deploy"
                frame.values[frame.names.indexOf("factoryMode")] > 0f -> "pad_factory"
                else -> "pad_normal"
            }
        visible(hint, docs.has(words))
        if (docs.has(words)) {
            docs.show(hint, words)
            if (words.startsWith("pad_")) {
                controls.actions.forEachIndexed { i, action ->
                    for (key in listOf(PadAction.ARMY, PadAction.INTERACT, PadAction.BACK)) {
                        hint.set("${key.name}_$i", action == key)
                    }
                }
            }
        }
        if (frame.resultDocument != result) {
            result = frame.resultDocument
            // In co-op the campaign is saved on the host. A demo's wins are not the player's.
            val mine = (!coopActive || coopHost) && !autoplay && frame.won
            if (mine && progress.record(mission, content.difficulties.indexOfFirst { it.id == difficulty } + 1)) {
                prefs.edit().putString(Progress.KEY, progress.encode()).apply()
            }
            refresh()
            // A demo run goes round again: the host takes both phones back to the lobby.
            if (result != null && coopActive && coopHost &&
                autoplay
            ) {
                main.postDelayed({ onAction("retry", null) }, DEMO_PAUSE_MILLIS)
            }
        }
        for (i in frame.names.indices) {
            val name = frame.names[i]
            val value = frame.values[i]
            hud.set(name, value)
            if (words.startsWith("pad_")) hint.set(name, value)
            bottom.set(name, value)
            launch.set(name, value)
            if (result != null) full.set(name, value)
        }
    }

    /** Puts the palette, the card or the army on the bottom panel and gives the panel that document's size. */
    private fun showBottom(frame: MatchFrame) {
        visible(bottom, frame.resultDocument == null)
        val name = frame.bottomDocument
        if (bottom.documentName != name) {
            docs.show(bottom, name)
            val width =
                when {
                    name.startsWith("palette") -> layout.paletteWidth(content.mission(mission).structures.count { it })
                    name.startsWith("army") -> layout.armyWidth(content.mission(mission).units.count { it })
                    else -> layout.cardWidth
                }
            val height = if (name == "card_fabricator") layout.fabricatorCard else layout.bottomBar
            bottom.layoutParams =
                bottom.layoutParams.apply {
                    this.width = px(width)
                    this.height = px(height)
                }
            // The thumb buttons make room for the taller card.
            val up = (layout.bottomBar - height) * density
            launch.translationY = up
            context.translationY = up
            buildShortcut.translationY = up
        }
    }

    // ---- Small things -------------------------------------------------------------------------------------

    private fun setting(key: String): Boolean =
        prefs.getBoolean(
            key,
            key == "particles" || key == "sound",
        )

    private fun applySettings() {
        val fps = setting("fps")
        val particles = setting("particles")
        val sound = setting("sound")
        val large = setting("largeStick")
        val sensitive = setting("sensitive")
        game { applySettings(fps, particles, sound, large, sensitive) }
    }

    private inline fun game(crossinline call: SiegeweaveGame.() -> Unit) {
        Gdx.app.postRunnable { game.call() }
    }

    private fun px(dp: Int): Int = if (dp < 0) dp else (dp * density + 0.5f).toInt()

    private fun visible(
        view: View,
        on: Boolean,
    ) {
        val wanted = if (on) View.VISIBLE else View.GONE
        if (view.visibility != wanted) view.visibility = wanted
    }

    private fun panel(
        width: Int,
        height: Int,
        gravity: Int,
        top: Int = 0,
        bottom: Int = 0,
        end: Int = 0,
        start: Int = 0,
    ): RcPanel {
        val view = RcPanel(activity, ::onAction)
        val params = FrameLayout.LayoutParams(px(width), px(height), gravity)
        params.topMargin = px(top)
        params.bottomMargin = px(bottom)
        params.marginEnd = px(end)
        params.marginStart = px(start)
        view.visibility = View.GONE
        root.addView(view, params)
        return view
    }

    private companion object {
        const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT

        /** Space round the panels in the thumb corner, in dp. */
        const val EDGE = 6
        const val DEMO_PAUSE_MILLIS = 3000L
    }
}
