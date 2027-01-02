package io.github.hoford.siegeweave.app

import io.github.hoford.siegeweave.uirc.RcDocuments
import io.github.hoford.siegeweave.uirc.RcPanel
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Android views for local controller feedback and TV remote navigation. No simulation authority. */
internal class PlayOverlay(private val root: FrameLayout, private val docs: RcDocuments, private val pan: (Float, Float) -> Unit) {
    private val density = root.resources.displayMetrics.density
    private fun dp(n: Int) = (density * n).toInt()
    private val cyan = 0xff64eaff.toInt()
    private val gold = 0xffffc65d.toInt()
    private val paper = 0xffedf6ff.toInt()
    private val ink = 0xf5081727.toInt()
    private fun surface(fill: Int, trim: Int) = GradientDrawable().apply {
        cornerRadius = dp(9).toFloat()
        setColor(fill)
        setStroke(dp(1).coerceAtLeast(1), trim)
    }

    private fun label(size: Float, color: Int) = TextView(root.context).apply {
        gravity = Gravity.CENTER
        textSize = size
        setTextColor(color)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

    private val art = List(2) { RcPanel(root.context) { _, _ -> } }
    private val lines = listOf(cyan, gold).map { color ->
        listOf(11, 14, 11, 11).mapIndexed { j, size ->
            label(size.toFloat(), if (j == 0 || j == 2) color else paper).apply {
                maxLines = if (j == 3) 2 else 1
                setAutoSizeTextTypeUniformWithConfiguration(8, size, 1, 1)
            }
        }
    }
    private val rails = listOf(cyan, gold).mapIndexed { i, color ->
        LinearLayout(root.context).apply {
            visibility = View.GONE
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = surface(0xba081727.toInt(), color)
            val edge = if (i == 0) Gravity.LEFT else Gravity.RIGHT
            root.addView(this, FrameLayout.LayoutParams(dp(182), dp(92), edge or Gravity.BOTTOM).apply {
                setMargins(dp(6), 0, dp(6), dp(8))
            })
            setPadding(dp(6), dp(3), dp(6), dp(3))
            val upper = LinearLayout(root.context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(art[i], LinearLayout.LayoutParams(dp(36), dp(36)))
                val names = LinearLayout(root.context).apply {
                    orientation = LinearLayout.VERTICAL
                    for (j in 0..2) addView(lines[i][j], LinearLayout.LayoutParams(-1, 0, if (j == 1) 1.3f else 1f))
                }
                addView(names, LinearLayout.LayoutParams(0, -1, 1f))
            }
            addView(upper, LinearLayout.LayoutParams(-1, 0, 1.6f))
            addView(lines[i][3], LinearLayout.LayoutParams(-1, 0, 1f))
        }
    }

    init {
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            for (rail in rails) {
                val width = (root.width * .28f).toInt().coerceAtMost(dp(186))
                if (width > 0 && rail.layoutParams.width != width) rail.layoutParams = rail.layoutParams.apply { this.width = width }
            }
        }
    }

    fun panels(enabled: Boolean, mixed: Boolean = false, hudHeight: Int = 0) {
        rails[0].visibility = if (enabled) View.VISIBLE else View.GONE
        val partner = rails[1]
        val params = partner.layoutParams as FrameLayout.LayoutParams
        val edge = Gravity.RIGHT or (if (mixed) Gravity.TOP else Gravity.BOTTOM)
        if (params.gravity != edge) {
            params.gravity = edge
            params.topMargin = if (mixed) hudHeight + dp(6) else 0
            partner.layoutParams = params
        }
        partner.visibility = if (enabled || mixed) View.VISIBLE else View.GONE
    }

    fun cards(left: PilotCard, right: PilotCard, settings: ControllerSettings) {
        fun key(action: PadAction) = listOf("A", "B", "Start", "X", "Y")[settings.actions.indexOf(action)]
        listOf(left, right).forEachIndexed { i, card ->
            val flight = card.mode == "FLIGHT"
            val prompt = card.prompt.lines().joinToString("\n") { line ->
                when {
                    line.startsWith("X ") -> key(PadAction.ARMY) + line.drop(1)
                    line.startsWith("Y ") -> key(PadAction.INTERACT) + line.drop(1)
                    else -> line
                }
            }
            val image = "pilot_" + card.icon
            docs.show(art[i], if (docs.has(image)) image else "pilot_flight")
            art[i].contentDescription = card.title
            val heading = "P${i + 1}    /    ${card.mode}"
            val title = if (card.mode == "ARMY") "Deploy ${card.title}" else card.title
            val detail = when {
                card.role.isEmpty() || card.detail.length > 12 -> card.detail
                card.detail == "Production" -> card.role
                else -> "${card.role}   ·   ${card.detail}"
            }
            val steps = if (flight) {
                prompt.lines().chunked(2).joinToString("\n") { it.joinToString("      ") }
            } else {
                "L1   ‹   ›   R1\n$prompt      ${key(PadAction.BACK)}   Back"
            }
            listOf(heading, title, detail, steps).forEachIndexed { j, text ->
                if (lines[i][j].text != text) lines[i][j].text = text
            }
        }
    }

    var onChrome: (Boolean) -> Unit = {}
    var controlsVisible = false
        private set

    private val gestures = GestureDetector(root.context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            viewer.performClick()
            return true
        }

        override fun onScroll(start: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!ended) {
                current = 0
                focus = 0
                if (controlsVisible) hide.run()
                pan(-dx, -dy)
            }
            return true
        }
    })

    private val viewer: FrameLayout = FrameLayout(root.context).apply {
        visibility = View.GONE
        root.addView(this, FrameLayout.LayoutParams(-1, -1))
        setOnTouchListener { _, event -> gestures.onTouchEvent(event) }
        setOnClickListener { if (controlsVisible && !ended) hide.run() else reveal() }
    }
    private val bar: LinearLayout = LinearLayout(root.context).apply {
        background = surface(0xc0081727.toInt(), 0xff476782.toInt())
        gravity = Gravity.CENTER
        visibility = View.GONE
        viewer.addView(this, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(14)
        })
    }
    private val hide: Runnable = Runnable {
        bar.visibility = View.GONE
        controlsVisible = false
        onChrome(false)
    }
    private var ended = false
    private var focus = 0
    private var current = 0
    private var choose: (Int) -> Unit = {}

    fun watch(players: Int, terminal: Boolean, select: (Int) -> Unit) {
        choose = select
        ended = terminal
        current = 0
        focus = 0
        viewer.visibility = View.VISIBLE
        bar.removeAllViews()
        val items = if (terminal) listOf("Retry", "Leave") else listOf("Fill", "Full map") + (1..players).map { "P$it" } + "Leave"
        items.forEachIndexed { index, name ->
            val button = label(14f, paper).apply {
                setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, 1)
                maxLines = 1
                text = name
                setOnClickListener { focus = index; activate() }
            }
            val slot = (root.resources.displayMetrics.widthPixels - dp(24)) / items.size
            bar.addView(button, LinearLayout.LayoutParams(minOf(dp(76), slot - dp(6)), dp(44)).apply {
                setMargins(dp(3), dp(5), dp(3), dp(5))
            })
        }
        root.removeCallbacks(hide)
        if (terminal) reveal() else hide.run()
    }

    fun clear() {
        root.removeCallbacks(hide)
        hide.run()
        viewer.visibility = View.GONE
        panels(false)
        choose = {}
    }

    private fun activate() {
        if (focus == bar.childCount - 1) return choose(-3)
        current = focus
        hide.run()
        choose(when (current) {
            0 -> -1
            1 -> -2
            else -> current - 2
        })
    }

    fun key(direction: Int) {
        if (bar.visibility != View.VISIBLE) {
            focus = current
            reveal()
        } else if (direction == 2) {
            if (ended) { focus = bar.childCount - 1; reveal() } else hide.run()
        } else if (direction == 0) activate()
        else {
            focus = (focus + direction).mod(bar.childCount)
            reveal()
        }
    }

    private fun reveal() {
        controlsVisible = true
        onChrome(true)
        bar.visibility = View.VISIBLE
        for (i in 0 until bar.childCount) {
            val button = bar.getChildAt(i) as TextView
            val color = if (i == bar.childCount - 1) 0xffffa28e.toInt() else cyan
            button.background = surface(if (i == focus) color else ink, if (i == current && !ended) color else ink)
            button.setTextColor(if (i == focus) ink else color)
        }
        root.removeCallbacks(hide)
        if (!ended) root.postDelayed(hide, 4200)
    }
}
