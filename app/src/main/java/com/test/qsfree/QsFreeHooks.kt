package com.test.qsfree

import android.os.Bundle
import android.util.Log
import android.view.View
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * ColorOS 17 SystemUI Control Center editor ("septiles").
 * 1. EditTileAdapter.setResizeEnabled: both areas get resize handles while editing.
 * 2. GridDataCache.gridData: single-size 1x1/2x1 tiles may switch between 1x1 and 2x1.
 * 3. LocationAlgHelper / DragResizeHelper: guards for OEM crashes in the unfinished resize gesture.
 * 4. One big top area: 6 rows while editing (4 by OEM); outside edit mode an empty lower area gets 0 rows.
 */
internal class QsFreeHooks(private val xposed: XposedInterface) {
    private val enteringEdit = ThreadLocal<Boolean>()
    @Volatile private var editMode = false
    @Volatile private var lowerTiles: Int? = null
    @Volatile private var calculatorInstance: Any? = null
    private val reportedFailure = AtomicBoolean(false)

    fun install(loader: ClassLoader) {
        installResize(loader)
        runCatching { installOneArea(loader) }.onFailure { log(Log.WARN, "Single top area unavailable", it) }
    }

    private fun installResize(loader: ClassLoader) {
        val boolType = Boolean::class.javaPrimitiveType!!
        val intType = Int::class.javaPrimitiveType!!
        val adapter = loader.loadClass(ADAPTER)
        val gridCache = loader.loadClass(GRID_CACHE)
        val spanSize = loader.loadClass(SPAN_SIZE)
        val spanCache = loader.loadClass(SPAN_CACHE)
        val editModeField = adapter.field("isEditMode")
        val col = spanSize.method("getColSpan")
        val row = spanSize.method("getRowSpan")
        val cache = spanCache.field("INSTANCE").get(null)
        val make = spanCache.method("spanSize", intType, intType)

        fun size(value: Any?): QsFreeRules.Size? = value?.let { QsFreeRules.Size(col.invoke(it) as Int, row.invoke(it) as Int) }

        before(adapter.method("setResizeEnabled", boolType)) { self, args ->
            args[0] = editModeField.getBoolean(checkNotNull(self))
        }
        before(gridCache.method("gridData", Long::class.javaPrimitiveType!!, spanSize, Any::class.java, List::class.java, boolType)) { _, args ->
            val current = size(args[1])
            val valid = (args[3] as? List<*>)?.map { size(it) ?: return@before }
            val sizes = QsFreeRules.expandedSizes(current, valid) ?: return@before
            args[3] = sizes.map { make.invoke(cache, it.col, it.row) }
        }
        // OEM bug: DeformAlgHelper asks about cells past the area edge and getLocTile throws
        // ArrayIndexOutOfBounds. A cell outside the area counts as occupied.
        loader.loadClass(LOCATION_ALG).declaredMethods
            .filter { it.name == "isLocationUsed" && it.returnType == boolType }
            .forEach { method ->
                hook(method) { chain ->
                    try {
                        chain.proceed()
                    } catch (_: IndexOutOfBoundsException) {
                        true
                    }
                }
            }
        loader.loadClass(DRAG_RESIZE).declaredMethods
            .filter { it.name == "onTouchEvent" || it.name == "onActionDown" }
            .forEach { method ->
                hook(method) { chain ->
                    try {
                        chain.proceed().also {
                            if (method.name == "onActionDown") diag("resize handle down -> $it")
                        }
                    } catch (error: Throwable) {
                        log(Log.WARN, "Resize gesture failed in ${method.name}; ignored", error)
                        false
                    }
                }
            }
    }

    private fun installOneArea(loader: ClassLoader) {
        val intType = Int::class.javaPrimitiveType!!
        val boolType = Boolean::class.javaPrimitiveType!!
        val personal = loader.loadClass(PERSONAL)
        val tiles = loader.loadClass(TILES)
        val areaProxy = loader.loadClass(AREA_PROXY)
        val calculator = loader.loadClass(CALCULATOR)
        val addTile = loader.loadClass(ADD_TILE)
        val forPersonal = areaProxy.field("isForPersonalArea")
        val lowerRows = calculator.field("noPersonalRowCountPort")
        val setLowerRows = calculator.method("setNoPersonalRowCountPort", intType)
        val areaProviderField = calculator.field("cellAreaProvider")
        val tilesRecycler = tiles.field("recyclerView")
        val addPanelView = addTile.field("addPanelView")

        hook(personal.method("onEnterEditMode", boolType)) { chain ->
            editMode = true
            enteringEdit.set(true)
            try {
                chain.proceed()
            } finally {
                enteringEdit.set(false)
            }
        }
        before(personal.method("onExitEditMode", boolType)) { _, _ -> editMode = false }
        before(areaProxy.method("updateAreaRow", intType)) { self, args ->
            if (!forPersonal.getBoolean(checkNotNull(self))) return@before
            val rows = args[0] as? Int ?: return@before
            args[0] = QsFreeRules.editRows(rows, enteringEdit.get() == true)
        }
        before(tiles.method("bindData", List::class.java)) { self, args ->
            val count = (args[0] as? List<*>)?.size ?: return@before
            val wasEmpty = lowerTiles == 0
            lowerTiles = count
            if (wasEmpty == (count == 0) || editMode) return@before
            // Emptiness changed outside edit mode: lay the areas out again after this bind.
            val provider = calculatorInstance?.let { areaProviderField.get(it) } ?: return@before
            val recycler = tilesRecycler.get(checkNotNull(self)) as? View ?: return@before
            recycler.post { safely { provider.javaClass.method("updateCellAreaConfig").invoke(provider) } }
        }
        after(calculator.method("allocateCellSpace", intType, boolType)) { self, args, _ ->
            val manager = checkNotNull(self)
            calculatorInstance = manager
            if (args[1] == true) return@after // landscape split layout: left as is
            if (!QsFreeRules.hideLowerArea(editMode, lowerTiles)) return@after
            if (lowerRows.getInt(manager) > 0) setLowerRows.invoke(manager, 0)
        }
        // The add-tile panel is sized to the lower area; keep it usable when that area has 0 rows.
        after(addTile.method("onEnterAddingMode", boolType, boolType, Bundle::class.java)) { self, args, _ ->
            if (args[0] != true) return@after
            val manager = calculatorInstance ?: return@after
            if (lowerRows.getInt(manager) > 0) return@after
            val panel = addPanelView.get(checkNotNull(self)) as? View ?: return@after
            val params = panel.layoutParams ?: return@after
            val minHeight = (panel.resources.displayMetrics.heightPixels * ADD_PANEL_MIN_SCREEN_SHARE).toInt()
            if (params.height in 0 until minHeight) {
                params.height = minHeight
                panel.layoutParams = params
            }
        }
        installTopAreaGrid(loader)
        log(Log.INFO, "Single top area hooks installed")
    }

    /**
     * The editor's data layer (add, resize, drag, rearrange in the top area) works on the shared tile grid,
     * 4 rows by default, so with a 6-row top area it reported "not enough space" and refused to resize tiles
     * in rows 5 and 6. Top-area actions (BaseActionForA) and the top-area resize-size query get a grid with
     * the top area's rows; the lower area keeps the original grid.
     */
    private fun installTopAreaGrid(loader: ClassLoader) {
        val intType = Int::class.javaPrimitiveType!!
        val gridClass = loader.loadClass(GRID_INFO)
        val userId = gridClass.field("userId")
        val gridCol = gridClass.field("gridCol")
        val gridRow = gridClass.field("gridRow")
        val newGrid = gridClass.getDeclaredConstructor(intType, intType, intType).apply { isAccessible = true }

        fun topAreaGrid(grid: Any?): Any? {
            if (grid == null || !gridClass.isInstance(grid)) return grid
            val rows = gridRow.getInt(grid)
            val wanted = QsFreeRules.topAreaGridRows(rows)
            return if (wanted == rows) grid else newGrid.newInstance(userId.getInt(grid), gridCol.getInt(grid), wanted)
        }

        // LocationAlgHelper keeps one static cell table for the top area and only allocates a page's table when
        // it is missing, so a table first built for 4 rows was reused for 6 and getLocTile overflowed (device
        // crash in DragSwapAlg). Give it the top area's rows and rebuild a table of the wrong size.
        val locationAlg = loader.loadClass(LOCATION_ALG)
        val pageTables = locationAlg.field("pageTileInfos")
        before(locationAlg.method("refreshPageUseInfos", gridClass, List::class.java)) { _, args ->
            val grid = topAreaGrid(args[0]) ?: return@before
            args[0] = grid
            val rows = gridRow.getInt(grid)
            val cols = gridCol.getInt(grid)
            val pages = pageTables.get(null) as? Array<Any?> ?: return@before
            for (index in pages.indices) {
                val table = pages[index] as? Array<*> ?: continue
                val tableCols = (table.firstOrNull() as? Array<*>)?.size
                if (table.size != rows || tableCols != cols) pages[index] = null
            }
        }
        // On "Done" TileEditInteractor.checkTiles validates the top area against the 4-row grid; a tile in
        // row 5 or 6 failed it and every change of the session was reverted (device test of 0.3).
        before(loader.loadClass(TILE_CHECK).method("checkTiles", List::class.java, gridClass)) { _, args ->
            args[1] = topAreaGrid(args[1])
        }
        val actionForA = loader.loadClass(ACTION_FOR_A)
        hook(actionForA.method("apply", List::class.java, gridClass, List::class.java, loader.loadClass(CONTINUATION))) { chain ->
            val args = chain.args.toTypedArray()
            safely { args[1] = topAreaGrid(args[1]) }
            val action = chain.thisObject?.javaClass?.simpleName
            if (args[1] != null) diag("top-area action $action grid=${args[1]} tiles=${(args[0] as? List<*>)?.size}")
            try {
                chain.proceed(args)
            } catch (error: Throwable) {
                log(Log.WARN, "top-area action $action failed", error)
                throw error
            }
        }
        val interactor = loader.loadClass(EDIT_INTERACTOR)
        val interactorGrid = interactor.field("gridInfo")
        hook(interactor.method("getActualSupportSize", intType)) { chain ->
            val self = chain.thisObject
            synchronized(interactorGrid) {
                val original = runCatching { interactorGrid.get(self) }.getOrNull()
                val enlarged = runCatching { topAreaGrid(original) }.getOrNull()
                val result = if (original == null || enlarged == null || enlarged === original) {
                    chain.proceed()
                } else {
                    interactorGrid.set(self, enlarged)
                    try {
                        chain.proceed()
                    } finally {
                        interactorGrid.set(self, original)
                    }
                }
                diag("resize sizes for top-area tile #${chain.args[0]} grid=${enlarged ?: original} -> $result")
                result
            }
        }
    }

    /** Test-build diagnostics, only for user actions in the editor (no per-frame calls). */
    private fun diag(message: String) = log(Log.INFO, "[diag] $message")

    private fun hook(method: Executable, hooker: XposedInterface.Hooker) {
        method.isAccessible = true
        xposed.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(hooker)
    }

    /** Runs [block] on a mutable copy of the arguments, then calls the original with them. */
    private fun before(method: Executable, block: (Any?, Array<Any?>) -> Unit) = hook(method) { chain ->
        val args = chain.args.toTypedArray()
        safely { block(chain.thisObject, args) }
        chain.proceed(args)
    }

    private fun after(method: Executable, block: (Any?, List<Any?>, Any?) -> Unit) = hook(method) { chain ->
        val result = chain.proceed()
        safely { block(chain.thisObject, chain.args, result) }
        result
    }

    private fun safely(block: () -> Unit) {
        runCatching(block).onFailure {
            if (reportedFailure.compareAndSet(false, true)) log(Log.WARN, "Control Center hook skipped", it)
        }
    }

    private fun log(priority: Int, message: String, error: Throwable? = null) {
        if (error == null) xposed.log(priority, QsFreeModule.TAG, message)
        else xposed.log(priority, QsFreeModule.TAG, message, error)
    }

    private fun Class<*>.field(name: String) = getDeclaredField(name).apply { isAccessible = true }
    private fun Class<*>.method(name: String, vararg types: Class<*>): Method =
        getDeclaredMethod(name, *types).apply { isAccessible = true }

    private companion object {
        const val ADAPTER = "com.oplus.systemui.plugins.qs.customize.view.EditTileAdapter"
        const val GRID_CACHE = "com.oplus.systemui.plugins.qs.customize.viewmodel.model.GridDataCache"
        const val SPAN_SIZE = "com.oplusos.systemui.common.model.SpanSize"
        const val SPAN_CACHE = "com.oplusos.systemui.common.model.SpanCache"
        const val DRAG_RESIZE = "com.oplus.systemui.plugins.qs.customize.view.animation.deform.DragResizeHelper"
        const val LOCATION_ALG = "com.oplus.systemui.plugins.qs.customize.data.algorithm.LocationAlgHelper"
        const val PERSONAL = "com.oplus.systemui.plugins.qs.customize.component.OplusQSPersonalComponent"
        const val TILES = "com.oplus.systemui.plugins.qs.customize.component.OplusQSTilesComponent"
        const val AREA_PROXY = "com.oplus.systemui.plugins.qs.customize.component.proxy.CellSizeChangeProxy"
        const val CALCULATOR = "com.oplus.systemui.plugins.qs.CellCalculatorManager"
        const val ADD_TILE = "com.oplus.systemui.plugins.qs.addtile.AddTileComponent"
        const val TILE_CHECK = "com.oplus.systemui.plugins.qs.customize.data.algorithm.TileCheckHelper"
        const val GRID_INFO = "com.oplus.systemui.plugins.qs.customize.data.model.GridInfoEntity"
        const val ACTION_FOR_A = "com.oplus.systemui.plugins.qs.customize.data.repo.changeaction.BaseActionForA"
        const val EDIT_INTERACTOR = "com.oplus.systemui.plugins.qs.customize.viewmodel.interactor.TileEditInteractor"
        const val CONTINUATION = "kotlin.coroutines.Continuation"
        const val ADD_PANEL_MIN_SCREEN_SHARE = 0.45f
    }
}
