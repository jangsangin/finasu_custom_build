package com.test.qsfree

/**
 * Row heights of the single box. Each row is as tall as the tallest unit height of the items covering it
 * (top-area capsules and media use the top area's short cell, round tiles with their label the lower
 * area's taller cell); a row nobody covers uses [defaultHeight]. Rows past the last one repeat the default.
 */
internal class RowLayout(
    places: List<GridPacker.Place>,
    unitHeights: List<Int>,
    private val defaultHeight: Int,
    private val gap: Int,
    extraRows: Int = 0,
) {
    val heights: IntArray
    val tops: IntArray

    init {
        val count = (places.maxOfOrNull { it.row + it.rows } ?: 0) + extraRows
        heights = IntArray(count)
        places.forEachIndexed { i, place ->
            val unit = unitHeights.getOrElse(i) { defaultHeight }
            for (r in place.row until place.row + place.rows) if (r < count) heights[r] = maxOf(heights[r], unit)
        }
        for (r in heights.indices) if (heights[r] <= 0) heights[r] = defaultHeight
        tops = IntArray(count)
        var y = 0
        for (r in 0 until count) {
            tops[r] = y
            y += heights[r] + gap
        }
    }

    val totalHeight: Int get() = if (tops.isEmpty()) 0 else tops.last() + heights.last()

    fun top(row: Int): Int = if (row < tops.size) tops[row] else totalHeight + gap + (row - tops.size) * (defaultHeight + gap)

    fun height(row: Int): Int = if (row < heights.size) heights[row] else defaultHeight

    /** Pixel height of rows [row, row + rows). */
    fun span(row: Int, rows: Int): Int = top(row + rows - 1) + height(row + rows - 1) - top(row)

    /** The row whose top is nearest to [y]. */
    fun rowNearestTop(y: Int): Int {
        var best = 0
        var row = 0
        while (true) {
            if (Math.abs(top(row) - y) < Math.abs(top(best) - y)) best = row
            if (top(row) > y) return best
            row++
        }
    }

    /** The row whose bottom edge is nearest to [y], at or after [from]. */
    fun rowNearestBottom(y: Int, from: Int): Int {
        var best = from
        var row = from
        while (true) {
            val bottom = top(row) + height(row)
            if (Math.abs(bottom - y) < Math.abs(top(best) + height(best) - y)) best = row
            if (bottom > y) return best
            row++
        }
    }
}
