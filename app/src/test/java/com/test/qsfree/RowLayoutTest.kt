package com.test.qsfree

import com.test.qsfree.GridPacker.Place
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class RowLayoutTest {
    // capsule row (short), media spanning two short rows, then a round-tile row (tall)
    private val layout = RowLayout(
        places = listOf(Place(0, 0, 2, 1), Place(0, 1, 2, 2), Place(0, 3, 1, 1)),
        unitHeights = listOf(200, 200, 320),
        defaultHeight = 320,
        gap = 10,
    )

    @Test fun rowsTakeTheirItemsHeight() {
        assertArrayEquals(intArrayOf(200, 200, 200, 320), layout.heights)
        assertArrayEquals(intArrayOf(0, 210, 420, 630), layout.tops)
        assertEquals(410, layout.span(1, 2))
        assertEquals(950, layout.totalHeight)
    }

    @Test fun rowsPastTheEndUseTheDefault() {
        assertEquals(960, layout.top(4))
        assertEquals(1290, layout.top(5))
    }

    @Test fun pixelsMapToTheNearestRow() {
        assertEquals(1, layout.rowNearestTop(250))
        assertEquals(3, layout.rowNearestTop(600))
        assertEquals(4, layout.rowNearestTop(1000))
        assertEquals(2, layout.rowNearestBottom(600, 1))   // bottom of row 2 is 620
        assertEquals(1, layout.rowNearestBottom(100, 1))   // never above the start row
    }
}
