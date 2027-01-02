package io.github.hoford.siegeweave.app

import com.badlogic.gdx.Game
import com.badlogic.gdx.Gdx
import com.badlogic.gdx.Screen
import io.github.hoford.siegeweave.ai.Commander
import io.github.hoford.siegeweave.content.GameContent
import io.github.hoford.siegeweave.net.CoopLink
import io.github.hoford.siegeweave.net.LocalIdentity
import io.github.hoford.siegeweave.net.LocalSession
import io.github.hoford.siegeweave.net.Message
import io.github.hoford.siegeweave.net.Protocol
import io.github.hoford.siegeweave.net.Transport
import io.github.hoford.siegeweave.render.BackdropScreen
import io.github.hoford.siegeweave.render.CharacterStage
import io.github.hoford.siegeweave.render.Insets
import io.github.hoford.siegeweave.render.MatchRunner
import io.github.hoford.siegeweave.render.MatchScreen
import io.github.hoford.siegeweave.render.RenderAssets
import io.github.hoford.siegeweave.render.SeatBot
import io.github.hoford.siegeweave.render.SoundBoard
import io.github.hoford.siegeweave.render.SpriteSheet
import io.github.hoford.siegeweave.sim.Activate
import io.github.hoford.siegeweave.sim.ArmyLaunched
import io.github.hoford.siegeweave.sim.CommandFeed
import io.github.hoford.siegeweave.sim.CommandRejected
import io.github.hoford.siegeweave.sim.CoresOverloaded
import io.github.hoford.siegeweave.sim.MatchSetup
import io.github.hoford.siegeweave.sim.MatchTrace
import io.github.hoford.siegeweave.sim.OreLanded
import io.github.hoford.siegeweave.sim.OreSurge
import io.github.hoford.siegeweave.sim.OreTethered
import io.github.hoford.siegeweave.sim.PowerUsed
import io.github.hoford.siegeweave.sim.RivalProfile
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.Simulation
import io.github.hoford.siegeweave.sim.StructureKind
import io.github.hoford.siegeweave.uirc.ContextAction
import io.github.hoford.siegeweave.uirc.MatchAction
import io.github.hoford.siegeweave.uirc.MatchActions
import io.github.hoford.siegeweave.uirc.MatchUiInput
import io.github.hoford.siegeweave.uirc.MatchVariables
import io.github.hoford.siegeweave.net.SpectatorFeed
import io.github.hoford.siegeweave.net.SpectatorHost
import java.io.File
import java.util.UUID

/** What to open on launch. The defaults give the title; the rest is for demos and performance runs. */
data class LaunchOptions(
    /** Mission to start at once, or 0 for the title. */
    val mission: Int = 0,
    val difficulty: String = "normal",
    /** True to let a bot play the player's seat too. */
    val autoplay: Boolean = false,
    val speed: Int = 1,
    /** "host" or "join" to go straight into two-phone play. */
    val coop: String = "",
    /** Above 0: link over TCP on this port instead of Bluetooth (debug builds). */
    val tcpPort: Int = 0,
    val tcpHost: String = "127.0.0.1",
    /** Debug: open every mission, whatever has been won. */
    val unlockAll: Boolean = false,
)

/** Everything needed to start one match. */
data class MatchRequest(
    /** Lets the UI tell this match's frames from an earlier match's. */
    val id: Int,
    val mission: Int,
    val difficulty: String,
    val autoplay: Boolean = false,
    val speed: Int = 1,
    val shared: Boolean = false,
)

/** One change of what the in-match documents show. Made on the render thread, read on the UI thread. */
class MatchFrame(
    val matchId: Int,
    val names: List<String>,
    val values: FloatArray,
    val bottomDocument: String,
    val context: ContextAction,
    val building: Boolean,
    /** The results document once the match is over. */
    val resultDocument: String?,
    val won: Boolean,
    /** Hint id, or "" for none. */
    val hint: String,
)

/** One change in the state of two-phone play. Made on the render thread, read on the UI thread. */
class CoopFrame(
    val stage: CoopLink.Stage,
    val host: Boolean,
    /** False while the link is down. During a match that means "reconnecting". */
    val linked: Boolean,
    /** Why it ended, once [stage] is closed: a [Protocol] `BYE_` code or [SiegeweaveGame.CLOSED_LOST]. */
    val closeReason: Int,
    val mission: Int,
    val difficulty: String,
    val meReady: Boolean,
    val partnerReady: Boolean,
    val players: Int,
    val readyCount: Int,
    val pilot: Int,
    val paused: Boolean,
    /** The id of the co-op match on screen, matching [MatchFrame.matchId]; 0 outside a match. */
    val matchId: Int,
    /** Seconds left to get the link back before the match is given up. */
    val reconnectSecs: Int,
    /** Values for the network overlay, in the order of [SiegeweaveGame.NET_STATS]. */
    val stats: FloatArray,
) {
    /** Compare live values before allocating a snapshot for the Android UI thread. */
    fun matches(
        link: CoopLink,
        reason: Int,
        id: Int,
        seconds: Int,
        currentStats: FloatArray,
    ): Boolean =
        stage == link.stage && host == link.host && linked == link.linked && closeReason == reason &&
            mission == link.localLobby.mission && difficulty == link.localLobby.difficulty &&
            meReady == link.localLobby.ready && partnerReady == (link.remoteLobby?.ready == true) &&
            readyCount == link.readyCount && paused == link.paused && matchId == id && reconnectSecs == seconds &&
            stats.contentEquals(currentStats)
}

/** Where the game sends what the RemoteCompose panels should show. Called on the render thread. */
interface MatchFrameSink {
    fun show(frame: MatchFrame)

    fun coop(frame: CoopFrame)
}

/**
 * The libGDX half of the app: the battlefield, the simulation clock and the bots. Everything the player reads
 * or taps besides the map is a RemoteCompose panel owned by [GameUi]; the two talk only through the calls
 * below (UI to game, on the render thread) and [MatchFrameSink] (game to UI).
 *
 * All methods must run on the render thread. [GameUi] posts them with `Gdx.app.postRunnable`.
 */
class SiegeweaveGame(
    private val content: GameContent,
    /** Screen edges the panels cover in a match, and beside the briefing. */
    private val matchInsets: Insets,
    private val previewInsets: Insets,
    private val sprites: SpriteSheet,
    private val sink: MatchFrameSink,
    val identity: LocalIdentity,
    private val stage: CharacterStage,
    private val records: File?,
) : Game() {
    private var recorder: MatchRecorder? = null

    private class Match(
        val request: MatchRequest,
        val runner: MatchRunner,
        val screen: MatchScreen,
        val variables: MatchVariables,
        val input: MatchUiInput,
        /** The seat played on this phone. */
        val seat: Int,
        /** True for a two-phone match. */
        val coop: Boolean,
    ) {
        val sent = FloatArray(variables.values.size)
        var first = true
        var bottom = ""
        var context = ContextAction.NONE
        var result: String? = null
        var hint = ""
        var hintSeconds = 0f

        /** Beginner's hints already given. */
        val told = HashSet<String>()
    }

    private lateinit var assets: RenderAssets
    private val sounds = SoundBoard()
    private var match: Match? = null
    private var showFps = false
    private var largeStick = false
    private var hideStick = false
    private var sensitive = false
    private var previewMission = 0
    private var particles = true

    // Two-phone play. The link lives here so the protocol runs on the thread that steps the simulation.
    private var coop: CoopLink? = null
    private var coopAutoplay = false
    private var coopMatchId = FIRST_COOP_MATCH_ID
    private var coopSent: CoopFrame? = null
    private var coopStage = CoopLink.Stage.WAITING
    private var downSeconds = 0f
    private var statsAge = 0f
    private var stalls = 0
    private var stallSeconds = 0f
    private var wasStalled = false
    private var endLogged = false
    private val stats = FloatArray(NET_STATS.size)

    override fun create() {
        assets = RenderAssets(sprites)
        setScreen(BackdropScreen())
    }

    /** Shows the plain backdrop for the full-screen menus. */
    fun showBackdrop() {
        if (coop?.stage == CoopLink.Stage.MATCH) return
        endMatch()
        show(BackdropScreen())
    }

    /** Shows mission [mission]'s map, idle, beside the briefing and lobby cards. */
    fun preview(mission: Int) {
        // A request from the lobby can arrive after the co-op match it preceded has started; the match stays.
        if (coop?.stage == CoopLink.Stage.MATCH) return
        endMatch()
        val sim = simulation(mission, "normal", seed = 0, players = 1)
        val runner = MatchRunner(sim, emptyList(), LocalSession())
        val screen = MatchScreen(assets, runner, SimConfig.HOST_SEAT, previewInsets, preview = true)
        screen.characters = stage
        previewMission = mission
        screen.onSketch = { x, y, start -> coop?.sketch(Message.Sketch(mission, x, y, start)) }
        show(screen)
    }

    fun editPlan(clear: Boolean) {
        (screen as? MatchScreen)?.editPlan(clear)
    }

    fun startMatch(request: MatchRequest) {
        if (coop != null) return
        val sim = simulation(request.mission, request.difficulty, System.nanoTime(), players = if (request.shared) 2 else 1)
        open(request, sim, SimConfig.HOST_SEAT, LocalSession(), coop = false)
    }

    private fun open(
        request: MatchRequest,
        sim: Simulation,
        seat: Int,
        feed: CommandFeed,
        coop: Boolean,
    ) {
        endMatch()
        val bots = ArrayList<SeatBot>()
        if (request.autoplay) {
            bots +=
                Commander(seat, content.difficulty("normal"), STAND_IN).let { SeatBot(it::decide) }
        }
        // The rival thinks on one phone only: this one when playing alone, the host's in co-op. Its orders
        // travel like any player's, so the other phone sees the same rival.
        if (seat == SimConfig.HOST_SEAT) {
            bots += Commander(SimConfig.RIVAL_SEAT, sim.setup.difficulty, sim.mission.rival).let { SeatBot(it::decide) }
        }
        val runner = MatchRunner(sim, bots, feed)
        // The host sees the complete ordered input stream, including both guests and the rival.
        if (seat == SimConfig.HOST_SEAT && records != null) {
            val trace = MatchTrace(sim, identity.appVersion, content.hash, request.autoplay)
            val file = File(records, "match-${System.currentTimeMillis()}-${UUID.randomUUID()}.sw.gz")
            val recording = MatchRecorder(sim, trace, file) { Gdx.app.error(TAG, "Match recording failed", it) }
            recorder = recording
        }
        if (seat == SimConfig.HOST_SEAT) {
            runner.recordTick = { commands ->
                recorder?.record(commands)
                broadcast?.publish(sim.tick - 1, commands)
            }
        }
        runner.speed = if (coop) 1 else request.speed.coerceIn(1, MAX_SPEED)
        val bounds = if (request.shared) {
            Insets(top = matchInsets.top + 29 * assets.dp, bottom = matchInsets.bottom)
        } else matchInsets
        val screen = MatchScreen(assets, runner, seat, bounds, shared = request.shared)
        // Two hands on one stick would only fight.
        screen.pilot.enabled = !request.autoplay
        screen.characters = stage
        screen.particles = particles
        screen.largeStick = largeStick
        screen.hideStick = hideStick
        screen.sensitive = sensitive
        val input = MatchUiInput(content.catalog.units.size)
        input.hasNext = request.mission < content.missions.size
        input.solo = !coop
        input.leader = !coop || seat == SimConfig.HOST_SEAT
        val started = Match(request, runner, screen, MatchVariables(sim, seat), input, seat, coop)
        screen.onTick = { s ->
            sounds.tick(s, seat)
            announce(started, s)
        }
        if (request.shared) {
            first = SharedPilot(runner, SimConfig.HOST_SEAT)
            second = SharedPilot(runner, SimConfig.JOINER_SEAT)
        }
        match = started
        show(screen)
    }

    /** Turns what just happened into hints: refusals, warnings, and a beginner's first steps. */
    private fun announce(
        m: Match,
        sim: Simulation,
    ) {
        val screen = m.screen
        val team = SimConfig.teamOf(m.seat)
        for (e in sim.events) {
            when (e) {
                is CommandRejected -> {
                    if (e.command.player == m.seat) {
                        val activation = e.command as? Activate
                        screen.hint =
                            when {
                                activation == null -> e.reason.name.lowercase()
                                sim.recharge(m.seat) > 0 -> "charging"
                                sim.remaining(team, activation.power) > 0 -> "already_active"
                                !sim.ships[m.seat].alive -> "ship_down"
                                else -> "need_${activation.power.name.lowercase()}"
                            }
                    }
                }

                is PowerUsed -> {
                    val who = if (SimConfig.teamOf(e.seat) == team) "ally" else "rival"
                    screen.hint = "${who}_${e.power.name.lowercase()}"
                }

                is ArmyLaunched -> {
                    if (e.team != team) screen.hint = "incoming"
                }

                is OreSurge -> {
                    screen.hint = "surge"
                }

                is CoresOverloaded -> {
                    screen.hint = "overload"
                }

                is OreLanded -> {
                    if (m.request.mission == 1 && m.told.add("ore")) screen.hint = "first_ore"
                }

                is OreTethered -> {
                    if (m.request.mission == 1 && e.seat == m.seat &&
                        m.told.add("tow")
                    ) {
                        screen.hint = "first_tow"
                    }
                }

                else -> {}
            }
        }
        if (m.request.mission == 1 && sim.reserveTotal(team) >= FIRST_RESERVE && m.told.add("reserve")) {
            screen.hint = "first_reserve"
        }
    }

    fun padMove(
        x: Float,
        y: Float,
    ) {
        if (x != 0f || y != 0f) match?.input?.padActive = true
        match?.screen?.padMove(x, y)
    }

    fun overview(player: Int, held: Boolean) {
        match?.screen?.holdOverview(player, held)
    }

    fun padZoom(factor: Float) {
        match?.screen?.padZoom(factor)
    }

    fun padAction(action: String) {
        val m = match ?: return
        val field = m.screen
        val sim = m.runner.sim
        if (field.paused || sim.finished || !field.pilot.enabled) return
        val input = m.input
        input.padActive = true
        field.hint = ""
        val here = input.underShip(sim, m.seat)
        if (input.armyOpen || input.factory != 0) {
            when {
                action == "previous" || action == "next" -> {
                    input.cycle(if (action == "next") 1 else -1, sim)
                }

                action == "army" && input.armyOpen -> {
                    matchAction("deploy", input.share.toString())
                }

                action == "interact" && input.factory != 0 -> {
                    if (field.selected == input.factory && sim.structure(input.factory) != null) {
                        matchAction("produce", sim.catalog.units[input.draft].id)
                    }
                    input.factory = 0
                    field.deselect()
                }

                action != "cancel" -> {
                    return
                }
            }
            if (action != "cancel") return
        }
        when (action) {
            "upgradeHere" -> {
                when {
                    here == null -> {
                        field.hint = "no_structure"
                    }

                    here.tier + 1 >= here.def.tiers.size -> {
                        field.hint = "max_tier"
                    }

                    here.def.tiers[here.tier + 1].cost > sim.flux(here.team) -> {
                        field.hint = "not_enough_flux"
                    }

                    else -> {
                        field.submit(
                            io.github.hoford.siegeweave.sim
                                .Upgrade(m.seat, here.id),
                        )
                    }
                }
            }

            "interact" -> {
                when {
                    here != null -> {
                        field.inspect(here.id)
                        if (here.def.kind == StructureKind.FABRICATOR && here.product >= 0) {
                            input.factory = here.id
                            input.draft = here.product
                        }
                    }

                    sim.relayInReach(sim.ships[m.seat]) -> {
                        matchAction("switch", null)
                    }

                    field.buildType < 0 -> {
                        padAction("next")
                    }

                    else -> {
                        field.buildType = -1
                        field.deselect()
                    }
                }
            }

            "previous", "next" -> {
                val options =
                    sim.catalog.structures.indices
                        .filter { sim.mission.structures[it] }
                if (options.isEmpty()) return
                val index = options.indexOf(field.buildType)
                val step = if (action == "next") 1 else -1
                val slot =
                    if (index < 0) {
                        if (step > 0) options.first() else options.last()
                    } else {
                        options[(index + step + options.size) % options.size]
                    }
                m.input.armyOpen = false
                if (field.buildType != slot) matchAction("pick", sim.catalog.structures[slot].id)
            }

            "buildHere" -> {
                if (field.buildType < 0) {
                    padAction("next")
                    field.hint = "pad_build"
                } else {
                    field.hint = ""
                    field.buildHere()
                }
            }

            "cancel" -> {
                input.factory = 0
                m.input.armyOpen = false
                field.buildType = -1
                field.deselect()
                field.hint = ""
            }

            "army" -> {
                matchAction("army", null)
            }
        }
    }

    /** A tap on an in-match document; see [MatchActions]. */
    fun matchAction(
        name: String,
        value: String?,
    ) {
        val m = match ?: return
        val screen = m.screen
        val input = m.input
        refreshInput(m)
        if (name == "deploy") value?.toIntOrNull()?.takeIf { it in listOf(25, 50, 100) }?.let { input.share = it }
        if (name == "produce" || name == "army" || name == "deselect") input.factory = 0
        when (val action = MatchActions.resolve(name, value, m.runner.sim, m.seat, input)) {
            is MatchAction.Submit -> {
                screen.hint = ""
                screen.submit(action.command)
                if (action.deselect) {
                    screen.deselect()
                    input.armyOpen = false
                }
            }

            is MatchAction.Hint -> {
                screen.hint = action.id
            }

            is MatchAction.Place -> {
                val on = screen.buildType != action.type
                screen.buildType = if (on) action.type else -1
                screen.hint = if (on && m.told.add("build")) "build_mode" else ""
            }

            MatchAction.BuildHere -> {
                screen.buildHere()
            }

            MatchAction.ToggleArmy -> {
                input.armyOpen = !input.armyOpen
                screen.deselect()
                screen.buildType = -1
            }

            is MatchAction.ToggleUnit -> {
                input.takes[action.unit] = !input.takes[action.unit]
            }

            MatchAction.Deselect -> {
                screen.deselect()
            }

            MatchAction.None -> {}
        }
    }

    /** Pauses or resumes. In co-op the pause is shared: either player can set or clear it. */
    fun setPaused(paused: Boolean) {
        val m = match ?: return
        if (m.coop) coop?.setPaused(paused) else m.screen.paused = paused
    }

    /** Steps the game speed through 1x, 2x and 4x. Solo only: in co-op both phones keep the same pace. */
    fun cycleSpeed() {
        val m = match ?: return
        if (m.coop) return
        val runner = m.runner
        runner.speed = if (runner.speed >= FASTEST_BUTTON_SPEED) 1 else runner.speed * 2
    }

    fun applySettings(
        showFps: Boolean,
        particles: Boolean,
        sound: Boolean,
        largeStick: Boolean,
        sensitive: Boolean,
        hideStick: Boolean,
    ) {
        this.hideStick = hideStick
        match?.screen?.hideStick = hideStick
        this.largeStick = largeStick
        this.sensitive = sensitive
        match?.screen?.largeStick = largeStick
        match?.screen?.sensitive = sensitive
        sounds.on = sound
        this.showFps = showFps
        this.particles = particles
        match?.screen?.particles = particles
    }

    var broadcast: SpectatorHost? = null
    private var first: SharedPilot? = null
    private var second: SharedPilot? = null
    private var onCards: ((PilotCard, PilotCard) -> Unit)? = null
    private var previousCards: Pair<PilotCard, PilotCard>? = null
    private var cardElapsed = 0f

    fun sharedPanels(enabled: Boolean) {
        match?.screen?.panels(enabled)
        first?.reset()
        second?.reset()
    }

    internal fun pilotCards(callback: (PilotCard, PilotCard) -> Unit) {
        onCards = callback
    }

    fun primaryAction(action: String) {
        if (match?.screen?.paused == false) first?.action(action)
    }

    fun panSpectator(dx: Float, dy: Float) {
        (screen as? MatchScreen)?.panViewer(dx, dy)
    }

    fun followPilot(index: Int) {
        (screen as? MatchScreen)?.viewPilot(index)
    }

    private var live: SpectatorFeed? = null
    private var playback: MatchRunner? = null
    private var updateDisplay: ((String) -> Unit)? = null
    private var lastDisplay = ""

    fun partnerMove(x: Float, y: Float) = match?.screen?.partnerMove(x, y)

    fun partnerAction(action: String) {
        if (match?.screen?.paused == false) second?.action(action)
    }

    fun display(callback: (String) -> Unit) {
        lastDisplay = ""
        updateDisplay = callback
    }

    fun watch(feed: SpectatorFeed, info: Message.Start, snapshot: Message.Snapshot) {
        val sim = simulation(info.mission, info.difficulty, info.seed, snapshot.epoch)
        sim.load(snapshot.state)
        require(sim.tick == snapshot.tick)
        val runner = MatchRunner(sim, emptyList(), feed)
        val field = MatchScreen(assets, runner, SimConfig.HOST_SEAT, Insets(top = matchInsets.top), watching = true)
        field.pilot.enabled = false
        field.characters = stage
        field.onTick = { sounds.tick(it, SimConfig.HOST_SEAT) }
        live = feed
        playback = runner
        show(field)
    }

    private fun displayStatus() {
        val report = updateDisplay ?: return
        val runner = playback
        val status = if (runner != null) {
            val sim = runner.sim
            val clock = sim.tick / SimConfig.TICK_HZ
            val state = when {
                sim.finished -> sim.outcome.name.replace('_', ' ')
                live?.disconnected == true -> "DISCONNECTED"
                live?.paused == true -> "PAUSED"
                runner.stalledSeconds > 1f -> "WAITING"
                else -> "LIVE"
            }
            fun hp(team: Int) = (sim.coreHp(team) + 999) / 1000
            "$state    •    ${sim.mission.name}    •    ${clock / 60}:${(clock % 60).toString().padStart(2, '0')}    •    Allies ${hp(0)}    /    Rival ${hp(1)}"
        } else return
        if (status != lastDisplay) {
            lastDisplay = status
            report(status)
        }
    }

    override fun render() {
        // The link first, so input that has arrived is in before the simulation steps.
        serviceCoop(Gdx.graphics.deltaTime)
        match?.let {
            broadcast?.paused = it.screen.paused
            broadcast?.admit(it.runner.sim)
        }
        playback?.speed = when (live?.queued ?: 0) {
            in 0..3 -> 1
            in 4..12 -> 2
            else -> 8
        }
        super.render()
        displayStatus()
        onCards?.let { update ->
            cardElapsed += Gdx.graphics.deltaTime
            if (cardElapsed >= .06f || previousCards == null) {
                cardElapsed = 0f
                val cards = (first?.card() ?: return@let) to (second?.card() ?: return@let)
                if (cards != previousCards) update(cards.first, cards.second)
                previousCards = cards
            }
        }
        match?.let { pushFrame(it, Gdx.graphics.deltaTime) }
    }

    // ---- Two-phone play -----------------------------------------------------------------------------------

    /** Starts hosting or joining. The UI finds the other phone and hands its link to [attachTransport]. */
    fun startCoop(
        host: Boolean,
        autoplay: Boolean,
    ) {
        leaveCoop()
        coop = CoopLink(host, identity, log = ::log)
        coopAutoplay = autoplay
        coopSent = null
        stats.fill(0f)
        statsAge = 0f
        nextWaitReport = 0L
        coopStage = CoopLink.Stage.WAITING
        downSeconds = 0f
        log("co-op ${if (host) "host" else "join"} started")
    }

    /** A link to the other phone, new or re-made after a drop. */
    fun attachTransport(link: Transport) {
        val current = coop
        if (current == null || current.stage == CoopLink.Stage.CLOSED) link.close() else current.attach(link)
    }

    /** This phone's lobby choices. The joiner's mission and difficulty follow the host's. */
    fun setLobby(
        mission: Int,
        difficulty: String,
        ready: Boolean,
    ) {
        val link = coop ?: return
        link.setLobby(
            if (link.host) Message.Lobby(mission, difficulty, ready) else link.localLobby.copy(ready = ready),
        )
    }

    /** Host: ends the match on both phones and returns them to the lobby. */
    fun coopToLobby() {
        val link = coop ?: return
        if (!link.host || link.stage != CoopLink.Stage.MATCH) return
        link.leaveMatch()
        preview(link.localLobby.mission)
    }

    /** Leaves two-phone play, telling the other phone. */
    fun leaveCoop() {
        val link = coop ?: return
        link.close()
        coop = null
        if (match?.coop == true) endMatch()
    }

    private fun serviceCoop(delta: Float) {
        val link = coop ?: return
        link.service()
        // HELLO can arrive a frame before the host's map. Avoid painting the default map in between.
        if (!link.host && link.stage == CoopLink.Stage.LOBBY && link.remoteLobby == null) return
        if (link.stage != coopStage) {
            log("co-op stage ${link.stage}")
            coopStage = link.stage
        }
        var closeReason = link.closeReason
        when (link.stage) {
            CoopLink.Stage.LOBBY -> {
                // The host took both phones back to the lobby.
                if (match?.coop == true) preview(link.localLobby.mission)
                if (previewMission == link.localLobby.mission && screen is MatchScreen) {
                    while (true) {
                        val point = link.takeSketch() ?: break
                        if (point.mission ==
                            previewMission
                        ) {
                            (screen as MatchScreen).receivePlan(
                                point.x,
                                point.y,
                                point.start,
                                link.trio && point.author == if (link.host) 3 else 4 - link.seat,
                            )
                        }
                    }
                }
                if (link.host && link.bothReady && link.localLobby.mission in 1..content.missions.size) {
                    beginCoopMatch(link, link.start(System.nanoTime()))
                }
            }

            CoopLink.Stage.MATCH -> {
                link.takeStart()?.let { beginCoopMatch(link, it) }
                runCoopMatch(link, delta)
                if (!link.linked && downSeconds > RECONNECT_SECONDS) {
                    log("co-op link not restored in ${RECONNECT_SECONDS.toInt()} s; giving up")
                    link.close()
                    closeReason = CLOSED_LOST
                }
            }

            else -> {}
        }
        statsAge += delta
        if (statsAge >= STATS_SECONDS || link.stage == CoopLink.Stage.CLOSED) {
            statsAge = 0f
            readStats(link)
        }
        val m = match?.takeIf { it.coop }
        val id = m?.request?.id ?: 0
        val seconds = (RECONNECT_SECONDS - downSeconds).toInt().coerceAtLeast(0)
        if (coopSent?.matches(link, closeReason, id, seconds, stats) != true) {
            val frame =
                CoopFrame(
                    link.stage,
                    link.host,
                    link.linked,
                    closeReason,
                    link.localLobby.mission,
                    link.localLobby.difficulty,
                    link.localLobby.ready,
                    link.remoteLobby?.ready == true,
                    if (link.trio) 3 else 2,
                    link.readyCount,
                    if (link.seat == 3) 3 else link.seat + 1,
                    link.paused,
                    id,
                    seconds,
                    stats.copyOf(),
                )
            coopSent = frame
            sink.coop(frame)
        }
        if (link.stage == CoopLink.Stage.CLOSED) {
            log("co-op closed, reason $closeReason")
            coop = null
            if (match?.coop == true) endMatch()
        }
    }

    private fun beginCoopMatch(
        link: CoopLink,
        start: Message.Start,
    ) {
        val session = link.session ?: return
        val sim =
            try {
                simulation(start.mission, start.difficulty, start.seed, players = if (link.trio) 3 else 2)
            } catch (e: RuntimeException) {
                log("cannot start the match the host sent: ${e.message}")
                link.close(Protocol.BYE_ERROR)
                return
            }
        val seat = link.seat
        val request = MatchRequest(++coopMatchId, start.mission, start.difficulty, coopAutoplay)
        open(request, sim, seat, session, coop = true)
        match?.screen?.onMark = { x, y -> link.mark(x, y) }
        downSeconds = 0f
        stalls = 0
        stallSeconds = 0f
        wasStalled = false
        endLogged = false
        log(
            "co-op match: mission ${start.mission} ${start.difficulty}, seat $seat" +
                if (start.resume) " (rejoined)" else "",
        )
    }

    private fun runCoopMatch(
        link: CoopLink,
        delta: Float,
    ) {
        val m = match?.takeIf { it.coop } ?: return
        val session = link.session ?: return
        val sim = m.runner.sim
        if (link.resumeWanted) link.resumeJoiner(sim)
        if (session.service(sim)) m.screen.stateReplaced()
        while (true) {
            val mark = link.takeMark() ?: break
            m.screen.mark(mark.x, mark.y, if (m.seat == 0) 1 else 0)
        }
        m.screen.paused = link.paused
        downSeconds = if (link.linked || sim.finished) 0f else downSeconds + delta

        // Count the waits for the other phone's input that the player could notice.
        val stalled = m.runner.stalledSeconds > 0f && link.linked && !link.paused
        if (stalled) stallSeconds += delta
        if (stalled && !wasStalled) stalls++
        wasStalled = stalled
        val waiting = m.runner.stalledSeconds > STALL_HINT_SECONDS
        if (waiting && m.screen.hint.isEmpty()) m.screen.hint = STALL
        if (!waiting && m.screen.hint == STALL) m.screen.hint = ""

        if (sim.finished && !endLogged) {
            endLogged = true
            log(
                "co-op match over: ${sim.outcome} at tick ${sim.tick}, hash %016x, desyncs ${session.desyncs}, ".format(
                    sim.stateHash(),
                ) +
                    "resyncs ${session.resyncs}, stalls $stalls (${(stallSeconds * 1000).toInt()} ms), " +
                    "round trip mean ${link.rttMeanMillis} ms, worst ${link.rttWorstMillis} ms over ${link.rttSamples} pings",
            )
        }
    }

    private var nextWaitReport = 0L

    private fun readStats(link: CoopLink) {
        val session = link.session
        val m = match?.takeIf { it.coop }
        stats[0] = link.rttMillis.toFloat()
        stats[1] = link.rttMeanMillis.toFloat()
        stats[2] = link.rttWorstMillis.toFloat()
        stats[3] = link.rttSamples.toFloat()
        stats[4] = if (session != null && m != null) session.lead(m.runner.sim.tick).toFloat() else 0f
        stats[5] = stalls.toFloat()
        stats[6] = (stallSeconds * 1000).toInt().toFloat()
        stats[7] = (session?.desyncs ?: 0).toFloat()
        stats[8] = (session?.resyncs ?: 0).toFloat()
        stats[9] = link.txRate.toFloat()
        stats[10] = link.rxRate.toFloat()
        stats[11] = link.txBytesPerSecond.toFloat()
        stats[12] = link.rxBytesPerSecond.toFloat()
        stats[13] = link.queuePeak.toFloat()
        stats[14] = (session?.delayTicks ?: 0).toFloat()
        if (session != null && m != null && System.nanoTime() >= nextWaitReport) {
            nextWaitReport = System.nanoTime() + 5_000_000_000
            log(
                "WaitStats tick=${m.runner.sim.tick} stalls=$stalls totalMs=${stats[6].toInt()}" +
                    " lead=${stats[4].toInt()} delay=${session.delayTicks} snapshots=${session.resyncs} desyncs=${session.desyncs}",
            )
        }
    }

    private fun log(message: String) = Gdx.app.log(TAG, message)

    private fun refreshInput(m: Match) {
        val input = m.input
        input.buildType = m.screen.buildType
        input.selected = m.screen.selected
        if (input.selected != input.factory || m.runner.sim.structure(input.factory) == null) input.factory = 0
        if (input.selected != 0) input.armyOpen = false
        input.speed = m.runner.speed
        input.fps = Gdx.graphics.framesPerSecond
        input.showFps = showFps
    }

    /** Reads the match into the document variables and tells the UI, but only when something changed. */
    private fun pushFrame(
        m: Match,
        delta: Float,
    ) {
        val screen = m.screen
        if (screen.hint.isEmpty() || screen.hint != m.hint || screen.hint == STALL) {
            m.hintSeconds = 0f
        } else {
            m.hintSeconds += delta
            if (m.hintSeconds > HINT_SECONDS) screen.hint = ""
        }
        refreshInput(m)
        val v = m.variables
        v.read(m.input)
        val changed =
            m.first || v.bottomDocument != m.bottom || v.context != m.context || v.resultDocument != m.result ||
                screen.hint != m.hint || !v.values.contentEquals(m.sent)
        if (!changed) return
        m.first = false
        m.bottom = v.bottomDocument
        m.context = v.context
        m.result = v.resultDocument
        m.hint = screen.hint
        v.values.copyInto(m.sent)
        sink.show(
            MatchFrame(
                m.request.id,
                v.names,
                v.values.copyOf(),
                v.bottomDocument,
                v.context,
                m.input.buildType >= 0 && v.context != ContextAction.NONE,
                v.resultDocument,
                v.won,
                screen.hint,
            ),
        )
    }

    private fun simulation(
        mission: Int,
        difficulty: String,
        seed: Long,
        players: Int,
    ): Simulation =
        Simulation(
            MatchSetup(content.catalog, content.mission(mission), content.difficulty(difficulty), seed, players),
        )

    override fun pause() {
        recorder?.checkpoint()
        super.pause()
    }

    private fun endMatch() {
        broadcast?.close()
        broadcast = null
        live?.close()
        live = null
        playback = null
        first = null
        second = null
        onCards = null
        previousCards = null
        updateDisplay = null
        recorder?.checkpoint()
        recorder = null
        match = null
    }

    private fun show(next: Screen) {
        val old = screen
        if (old is MatchScreen && next is MatchScreen) next.reuseTerrain(old)
        setScreen(next)
        old?.dispose()
    }

    override fun dispose() {
        endMatch()
        screen?.dispose()
        assets.dispose()
        sounds.dispose()
    }

    companion object {
        /** [CoopFrame.closeReason] when the link dropped and did not come back in time. */
        const val CLOSED_LOST: Int = 100

        /** The network overlay's variables, in the order of [CoopFrame.stats]. */
        val NET_STATS: List<String> =
            listOf(
                "rtt",
                "rttMean",
                "rttWorst",
                "rttSamples",
                "lead",
                "stalls",
                "stallMillis",
                "desyncs",
                "resyncs",
                "txRate",
                "rxRate",
                "txBytes",
                "rxBytes",
                "queue",
                "window",
            )

        private const val TAG = "Siegeweave"
        private const val FIRST_COOP_MATCH_ID = 1_000_000
        private const val RECONNECT_SECONDS = 60f
        private const val STATS_SECONDS = 0.5f
        private const val STALL_HINT_SECONDS = 0.7f
        private const val STALL = "stall"
        private const val FIRST_RESERVE = 8

        /** How a bot in a player's seat plays. */
        private val STAND_IN = RivalProfile("Stand-in", 1000, 1000, 1000)
        const val MAX_SPEED = 8
        const val FASTEST_BUTTON_SPEED = 4
        const val HINT_SECONDS = 3f
    }
}
