package com.test.qsfree

/**
 * Control Center tile resizing in edit mode (ColorOS 17 SystemUI, "septiles" editor).
 *
 * OEM state: resizing exists but is hidden. The personal area enables it only with the debug property
 * debug.qs.tile.resize, the main tile area passes a hard-coded false, and most tiles list a single size in
 * septiles_contain_allsystem_config.json, so they never show a resize handle.
 */
internal object QsFreeRules {
    data class Size(val col: Int, val row: Int)

    private val ONE_X_ONE = Size(1, 1)
    private val TWO_X_ONE = Size(2, 1)
    private val SMALL_SIZES = listOf(ONE_X_ONE, TWO_X_ONE)

    /** OEM edit mode gives the top (personal) area exactly 4 rows; the free layout gives it 6. The OEM caps
     * both areas together at 8 rows, so the lower area keeps 2 rows while editing: tiles can still be dragged
     * up from it, and the add-tile panel (sized to the lower area) still has room. */
    const val OEM_EDIT_ROWS = 4
    const val FREE_EDIT_ROWS = 6

    fun editRows(requested: Int, enteringEditMode: Boolean): Int =
        if (enteringEditMode && requested == OEM_EDIT_ROWS) FREE_EDIT_ROWS else requested

    /** The editor's data layer lays the top area out on the shared tile grid (4 rows); give it the top area's rows. */
    fun topAreaGridRows(gridRows: Int): Int = maxOf(gridRows, FREE_EDIT_ROWS)

    /** Outside edit mode the lower area is hidden once every tile has moved to the top area. */
    fun hideLowerArea(editMode: Boolean, lowerTiles: Int?): Boolean = !editMode && lowerTiles == 0

    /**
     * New valid sizes for a tile, or null to keep the OEM list. Only 1x1 tiles (the round tiles of the lower
     * area) gain 2x1, and keep 1x1 so they can shrink back. The top area merges two columns into one cell,
     * so 2x1 is its smallest size: its 2x1 tiles never get 1x1 (that size broke the layout on device).
     */
    fun expandedSizes(current: Size?, valid: List<Size>?): List<Size>? {
        if (current !in SMALL_SIZES) return null
        val distinct = valid.orEmpty().distinct()
        if (distinct.size > 1) return null
        val oneByOneTile = current == ONE_X_ONE || distinct == listOf(ONE_X_ONE)
        return if (oneByOneTile) SMALL_SIZES else null
    }
}
