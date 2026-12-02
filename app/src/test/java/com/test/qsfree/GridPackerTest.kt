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
}
