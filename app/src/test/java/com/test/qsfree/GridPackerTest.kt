package com.test.qsfree

import com.test.qsfree.GridPacker.Place
import com.test.qsfree.GridPacker.Span
import org.junit.Assert.assertEquals
import org.junit.Test

class GridPackerTest {
    @Test fun stockLayoutIsReproduced() {
        // wifi, bluetooth (capsules), media 2x2, sliders 2x2, my device, ring mode, then four round tiles
        val spans = listOf(Span(2, 1), Span(2, 1), Span(2, 2), Span(2, 2), Span(2, 1), Span(2, 1)) +
            List(4) { Span(1, 1) }
        val places = GridPacker.pack(spans, 4)
        assertEquals(Place(0, 0, 2, 1), places[0])
        assertEquals(Place(2, 0, 2, 1), places[1])
        assertEquals(Place(0, 1, 2, 2), places[2])
        assertEquals(Place(2, 1, 2, 2), places[3])
        assertEquals(Place(0, 3, 2, 1), places[4])
        assertEquals(Place(2, 3, 2, 1), places[5])
        assertEquals((0..3).map { Place(it, 4, 1, 1) }, places.drop(6))
    }

    @Test fun smallItemsFillGapsLeftByLargeOnes() {
        val places = GridPacker.pack(listOf(Span(3, 1), Span(2, 1), Span(1, 1)), 4)
        assertEquals(Place(0, 0, 3, 1), places[0])
        assertEquals(Place(0, 1, 2, 1), places[1])
        assertEquals(Place(3, 0, 1, 1), places[2])
    }

    @Test fun oversizedSpansAreClamped() {
        assertEquals(Place(0, 0, 4, 1), GridPacker.pack(listOf(Span(9, 0)), 4).single())
    }

    @Test fun savedPlacesWinAndTheRestFillsAround() {
        val spans = listOf(Span(2, 1), Span(1, 1), Span(1, 1))
        val saved = listOf(Place(2, 3, 2, 4), null, Place(0, 0, 1, 1))
        val places = GridPacker.arrange(spans, saved, 4)
        assertEquals(Place(2, 3, 2, 4), places[0])  // saved size kept
        assertEquals(Place(1, 0, 1, 1), places[1])
        assertEquals(Place(0, 0, 1, 1), places[2])
    }

    @Test fun invalidOrOverlappingSavedPlacesArePackedAgain() {
        val spans = listOf(Span(1, 1), Span(1, 1), Span(2, 1))
        val saved = listOf(Place(0, 0, 2, 2), Place(1, 1, 1, 1), Place(3, 0, 2, 1))
        val places = GridPacker.arrange(spans, saved, 4)
        assertEquals(Place(0, 0, 2, 2), places[0])
        assertEquals(Place(2, 0, 1, 1), places[1])  // overlapped item 0
        assertEquals(Place(2, 1, 2, 1), places[2])  // past the last column
    }

    @Test fun relocatePushesCoveredItemsToFreeCells() {
        val places = listOf(Place(0, 0, 2, 1), Place(2, 0, 1, 1), Place(3, 0, 1, 1))
        val moved = GridPacker.relocate(places, 0, Place(2, 0, 2, 2), 4)!!
        assertEquals(Place(2, 0, 2, 2), moved[0])
        assertEquals(Place(0, 0, 1, 1), moved[1])
        assertEquals(Place(1, 0, 1, 1), moved[2])
        assertEquals(null, GridPacker.relocate(places, 0, Place(3, 0, 2, 1), 4))
    }
}
