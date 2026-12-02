package com.test.qsfree

import com.test.qsfree.QsFreeRules.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QsFreeRulesTest {
    private val small = listOf(Size(1, 1), Size(2, 1))

    @Test fun singleSizeSmallTilesGainTheOtherSmallSize() {
        assertEquals(small, QsFreeRules.expandedSizes(Size(1, 1), null))
        assertEquals(small, QsFreeRules.expandedSizes(Size(1, 1), listOf(Size(1, 1))))
        assertEquals(small, QsFreeRules.expandedSizes(Size(2, 1), listOf(Size(1, 1)))) // round tile made wide
    }

    @Test fun topAreaCapsulesNeverGetOneByOne() {
        assertNull(QsFreeRules.expandedSizes(Size(2, 1), listOf(Size(2, 1))))
        assertNull(QsFreeRules.expandedSizes(Size(2, 1), emptyList()))
        assertNull(QsFreeRules.expandedSizes(Size(2, 1), null))
    }

    @Test fun oemMultiSizeTilesAndLargeBlocksAreKept() {
        assertNull(QsFreeRules.expandedSizes(Size(2, 2), listOf(Size(2, 2), Size(4, 2)))) // media
        assertNull(QsFreeRules.expandedSizes(Size(2, 1), listOf(Size(4, 1), Size(2, 1))))
        assertNull(QsFreeRules.expandedSizes(Size(2, 2), listOf(Size(2, 2))))            // sliders
        assertNull(QsFreeRules.expandedSizes(Size(1, 2), null))
        assertNull(QsFreeRules.expandedSizes(null, null))
    }

    @Test fun onlyTheEditModeRequestGrowsTheTopArea() {
        assertEquals(6, QsFreeRules.editRows(4, enteringEditMode = true))
        assertEquals(4, QsFreeRules.editRows(4, enteringEditMode = false)) // rows really used, normal mode
        assertEquals(3, QsFreeRules.editRows(3, enteringEditMode = true))
    }

    @Test fun lowerAreaHidesOnlyWhenEmptyOutsideEditMode() {
        assertEquals(true, QsFreeRules.hideLowerArea(editMode = false, lowerTiles = 0))
        assertEquals(false, QsFreeRules.hideLowerArea(editMode = true, lowerTiles = 0))
        assertEquals(false, QsFreeRules.hideLowerArea(editMode = false, lowerTiles = 3))
        assertEquals(false, QsFreeRules.hideLowerArea(editMode = false, lowerTiles = null))
    }

    @Test fun topAreaDataGridMatchesTheBiggerTopArea() {
        assertEquals(6, QsFreeRules.topAreaGridRows(4))
        assertEquals(6, QsFreeRules.topAreaGridRows(2))
        assertEquals(7, QsFreeRules.topAreaGridRows(7))
    }
}
