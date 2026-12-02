package com.test.qsfree

/** First-fit packing of items into a grid of [columns] columns, in order, row by row. */
internal object GridPacker {
    const val COLUMNS = 4

    data class Span(val cols: Int, val rows: Int)

    data class Place(val col: Int, val row: Int, val cols: Int, val rows: Int)

    fun pack(spans: List<Span>, columns: Int): List<Place> {
        val used = ArrayList<BooleanArray>()
        fun free(col: Int, row: Int, cols: Int, rows: Int): Boolean {
            for (r in row until row + rows) {
                val line = used.getOrNull(r) ?: continue
                for (c in col until col + cols) if (line[c]) return false
            }
            return true
        }
        fun mark(place: Place) {
            while (used.size < place.row + place.rows) used += BooleanArray(columns)
            for (r in place.row until place.row + place.rows) for (c in place.col until place.col + place.cols) used[r][c] = true
        }
        return spans.map { span ->
            val cols = span.cols.coerceIn(1, columns)
            val rows = span.rows.coerceAtLeast(1)
            var row = 0
            var place: Place? = null
            while (place == null) {
                for (col in 0..columns - cols) {
                    if (free(col, row, cols, rows)) {
                        place = Place(col, row, cols, rows)
                        break
                    }
                }
                row++
            }
            place.also(::mark)
        }
    }

    private fun Place.overlaps(other: Place) =
        col < other.col + other.cols && other.col < col + cols && row < other.row + other.rows && other.row < row + rows

    private fun fits(place: Place, columns: Int) = place.col >= 0 && place.row >= 0 && place.col + place.cols <= columns

    /**
     * Places items at their saved place when it is valid and free (in order), then packs the others into
     * the free cells first-fit. [saved] is aligned with [spans]; a saved place keeps its own size.
     */
    fun arrange(spans: List<Span>, saved: List<Place?>, columns: Int): List<Place> {
        val result = arrayOfNulls<Place>(spans.size)
        val taken = ArrayList<Place>()
        saved.forEachIndexed { index, place ->
            if (place != null && place.cols >= 1 && place.rows >= 1 && fits(place, columns) && taken.none { it.overlaps(place) }) {
                result[index] = place
                taken += place
            }
        }
        spans.forEachIndexed { index, span ->
            if (result[index] == null) result[index] = firstFree(span, taken, columns).also { taken += it }
        }
        return result.map { checkNotNull(it) }
    }

    /**
     * Moves or resizes item [index] to [target]; items it now covers are re-packed first-fit around the
     * rest, keeping their order. Returns null when [target] does not fit the columns.
     */
    fun relocate(places: List<Place>, index: Int, target: Place, columns: Int): List<Place>? {
        if (target.cols < 1 || target.rows < 1 || !fits(target, columns)) return null
        val result = places.toMutableList()
        result[index] = target
        val displaced = places.indices.filter { it != index && result[it].overlaps(target) }
        val taken = result.filterIndexed { i, _ -> i !in displaced }.toMutableList()
        displaced.forEach { i ->
            result[i] = firstFree(Span(places[i].cols, places[i].rows), taken, columns).also { taken += it }
        }
        return result
    }

    private fun firstFree(span: Span, taken: List<Place>, columns: Int): Place {
        val cols = span.cols.coerceIn(1, columns)
        val rows = span.rows.coerceAtLeast(1)
        var row = 0
        while (true) {
            for (col in 0..columns - cols) {
                val candidate = Place(col, row, cols, rows)
                if (taken.none { it.overlaps(candidate) }) return candidate
            }
            row++
        }
    }
}
