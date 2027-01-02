package io.github.hoford.siegeweave.render

/**
 * Pan and zoom over the map. World units are tiles with x right and y down, like the simulation; screen units
 * are pixels with y down, like touch input. Pure math, so it can be tested without a GL context.
 */
class WorldCamera(
    private val mapWidth: Int,
    private val mapHeight: Int,
    /** Tiles to show from top to bottom at first; 0 shows the whole map. */
    private val tilesHigh: Float = 0f,
    /** Tiles the view may go past each edge of the map, so what is there can be moved clear of the controls. */
    private val margin: Float = 0f,
    /** Tiles to show from side to side at first, at least; a squarer screen then shows more from top to bottom. */
    private val tilesWide: Float = 0f,
) {
    var screenWidth: Float = 1f
        private set
    var screenHeight: Float = 1f
        private set
    private var topInset = 0f
    private var bottomInset = 0f
    private var leftInset = 0f
    private var rightInset = 0f

    /** Centre of the view, in tiles. */
    var centerX: Float = mapWidth / 2f
        private set
    var centerY: Float = mapHeight / 2f
        private set

    /** Zoom: screen pixels per tile. */
    var pixelsPerTile: Float = 1f
        private set

    /** Zoom at which the whole map just fits between the HUD bars. */
    val fitPixelsPerTile: Float
        get() = minOf((screenWidth - leftInset - rightInset) / mapWidth, (screenHeight - topInset - bottomInset) / mapHeight)

    /** Fill the viewport without stretching tiles. The outer walls may lie beyond the display. */
    val fillPixelsPerTile: Float
        get() = maxOf((screenWidth - leftInset - rightInset) / mapWidth, (screenHeight - topInset - bottomInset) / mapHeight)

    fun fill(scale: Float = 1f) {
        pixelsPerTile = fillPixelsPerTile * scale
        clamp()
    }

    /** Keep both pilot rings visible. Zoom out immediately when necessary, ease back in. */
    fun framePair(x1: Float, y1: Float, x2: Float, y2: Float, delta: Float) {
        val spanX = kotlin.math.abs(x2 - x1) + 3f
        val spanY = kotlin.math.abs(y2 - y1) + 3f
        val target = minOf(fillPixelsPerTile, screenWidth / spanX, screenHeight / spanY)
        val blend = (delta * 5f).coerceIn(0f, 1f)
        pixelsPerTile = minOf(target, pixelsPerTile + (target - pixelsPerTile) * blend)
        clamp()
        val midX = (x1 + x2) * .5f
        val midY = (y1 + y2) * .5f
        val roomX = ((screenWidth / pixelsPerTile - spanX) * .5f).coerceAtLeast(0f)
        val roomY = ((screenHeight / pixelsPerTile - spanY) * .5f).coerceAtLeast(0f)
        centerX = (centerX + (midX - centerX) * blend).coerceIn(midX - roomX, midX + roomX)
        centerY = (centerY + (midY - centerY) * blend).coerceIn(midY - roomY, midY + roomY)
        clamp()
    }

    /** Sets the screen size and the panels the map should stay clear of, keeping the view where it was. */
    fun resize(
        width: Float,
        height: Float,
        top: Float,
        bottom: Float,
        left: Float = 0f,
        right: Float = 0f,
    ) {
        val first = screenWidth <= 1f
        screenWidth = width
        screenHeight = height
        topInset = top
        bottomInset = bottom
        leftInset = left
        rightInset = right
        if (first) pixelsPerTile = if (tilesHigh > 0f) startPixelsPerTile() else fitPixelsPerTile
        clamp()
    }

    private fun startPixelsPerTile(): Float {
        val high = (screenHeight - topInset - bottomInset) / tilesHigh
        return if (tilesWide > 0f) minOf(high, (screenWidth - leftInset - rightInset) / tilesWide) else high
    }

    fun worldX(screenX: Float): Float = centerX + (screenX - viewMidX()) / pixelsPerTile

    fun worldY(screenY: Float): Float = centerY + (screenY - viewMidY()) / pixelsPerTile

    fun screenX(worldX: Float): Float = viewMidX() + (worldX - centerX) * pixelsPerTile

    fun screenY(worldY: Float): Float = viewMidY() + (worldY - centerY) * pixelsPerTile

    /** Drags the map by a finger movement in pixels. */
    fun pan(
        dx: Float,
        dy: Float,
    ) {
        centerX -= dx / pixelsPerTile
        centerY -= dy / pixelsPerTile
        clamp()
    }

    /** Moves the centre a [share] of the way to a point, 1 for all of it. */
    fun follow(
        x: Float,
        y: Float,
        share: Float,
    ) {
        centerX += (x - centerX) * share
        centerY += (y - centerY) * share
        clamp()
    }

    /** Multiplies the zoom by [factor], keeping the middle of the view where it is. */
    fun zoomBy(factor: Float) {
        pixelsPerTile *= factor
        clamp()
    }

    private fun viewMidX(): Float = leftInset + (screenWidth - leftInset - rightInset) / 2f

    /** Middle of the strip between the HUD bars. */
    private fun viewMidY(): Float = topInset + (screenHeight - topInset - bottomInset) / 2f

    /** Keeps the view on the map: centred on any axis where the whole map fits, edge-limited otherwise. */
    private fun clamp() {
        pixelsPerTile = pixelsPerTile.coerceIn(fitPixelsPerTile, fitPixelsPerTile * MAX_ZOOM)
        val halfW = (screenWidth - leftInset - rightInset) / 2f / pixelsPerTile
        val halfH = (screenHeight - topInset - bottomInset) / 2f / pixelsPerTile
        centerX =
            if (halfW * 2 >=
                mapWidth + 2 * margin
            ) {
                mapWidth / 2f
            } else {
                centerX.coerceIn(halfW - margin, mapWidth - halfW + margin)
            }
        centerY =
            if (halfH * 2 >=
                mapHeight + 2 * margin
            ) {
                mapHeight / 2f
            } else {
                centerY.coerceIn(halfH - margin, mapHeight - halfH + margin)
            }
    }

    companion object {
        const val MAX_ZOOM: Float = 5f
    }
}
