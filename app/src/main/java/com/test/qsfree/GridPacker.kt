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
}
