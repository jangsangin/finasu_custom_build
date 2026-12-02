package com.test.qsfree

import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ScrollView
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

/**
 * Stage 1 of the single Control Center box: outside edit mode, the top (personal) area and the lower tile
 * area are hidden and every item of both is shown in one grid of our own (4 columns of the lower area's
 * cell size). The views are the stock ones: each item is created and bound by its own area's adapter, so
 * tiles, media and sliders look and behave as usual. Positions come from [GridPacker]; there is no
 * editing yet. In the stock edit mode the stock areas come back so tiles can still be added and removed.
 */
internal class UnifiedGrid(private val xposed: XposedInterface, private val loader: ClassLoader) {
    private class Area(val component: Any, val recycler: ViewGroup)

    private class Item(val holder: Any, val view: View, val key: Long)

    private var personal: Area? = null
    private var other: Area? = null
    private var root: ViewGroup? = null
    private var pageIndicator: View? = null
    private var container: FrameLayout? = null
    /** Scrolls the grid when it is taller than the space of the two stock areas. */
    private var scroller: ScrollView? = null
    private val items = LinkedHashMap<Long, Item>()
    private var editMode = false
    private var listening = false
    private var rebuildPosted = false
    private var reportedFailure = false
    private var lastSummary = ""

    fun install() {
        val rootComponent = loader.loadClass(ROOT_COMPONENT)
        hookAfter(rootComponent.declaredMethods.first { it.name == "onViewAttached" && it.parameterCount == 0 }) { self ->
            attach(checkNotNull(self))
        }
        val adapter = loader.loadClass(EDIT_ADAPTER)
        hookAfter(adapter.declaredMethods.first { it.name == "submitList" && it.parameterCount == 3 }) { _ -> postRebuild() }
        val personalClass = loader.loadClass(PERSONAL)
        hookAfter(personalClass.getDeclaredMethod("onEnterEditMode", Boolean::class.javaPrimitiveType)) { _ -> setEditMode(true) }
        hookAfter(personalClass.getDeclaredMethod("onExitEditMode", Boolean::class.javaPrimitiveType)) { _ -> setEditMode(false) }
        val setListening = personalClass.getDeclaredMethod("setListening", Boolean::class.javaPrimitiveType)
        xposed.hook(setListening.accessible()).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
            val result = chain.proceed()
            safely { updateListening(chain.args[0] == true) }
            result
        }
        log(Log.INFO, "Unified grid hooks installed")
    }

    private fun attach(component: Any) {
        val type = component.javaClass
        val personalComponent = type.field("qsPersonalComponent").get(component) ?: return
        val otherComponent = type.field("qsOtherTilesComponent").get(component) ?: return
        val personalView = type.field("personalContainerView").get(component) as? ViewGroup ?: return
        val otherView = type.field("otherTilesContainerView").get(component) as? ViewGroup ?: return
        personal = Area(personalComponent, personalView)
        other = Area(otherComponent, otherView)
        pageIndicator = runCatching { type.field("pageIndicatorParent").get(component) as? View }.getOrNull()
        val rootView = findRoot(personalView) ?: return
        root = rootView
        scroller?.let { (it.parent as? ViewGroup)?.removeView(it) }
        items.clear()
        val grid = FrameLayout(rootView.context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val scroll = ScrollView(rootView.context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(grid, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0))
        }
        rootView.addView(scroll, FrameLayout.LayoutParams(0, 0))
        container = grid
        scroller = scroll
        // Follow the stock areas' place (they keep their layout, only hidden).
        scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                safely { followStockAreas() }
                return true
            }
        })
        log(Log.INFO, "Unified grid attached under ${rootView.javaClass.simpleName}")
        postRebuild()
    }

    private fun findRoot(view: View): ViewGroup? {
        var current = view.parent
        while (current is ViewGroup) {
            if (current.javaClass.name == ROOT_VIEW) return current
            current = current.parent
        }
        return view.parent as? ViewGroup
    }

    private fun setEditMode(enabled: Boolean) {
        editMode = enabled
        safely {
            applyStockVisibility()
            if (!enabled) postRebuild()
        }
    }

    private fun applyStockVisibility() {
        val hideStock = !editMode && container != null
        val stockVisibility = if (hideStock) View.INVISIBLE else View.VISIBLE
        personal?.recycler?.visibility = stockVisibility
        other?.recycler?.visibility = stockVisibility
        pageIndicator?.visibility = stockVisibility
        scroller?.visibility = if (hideStock) View.VISIBLE else View.GONE
    }

    private fun followStockAreas() {
        val grid = scroller ?: return
        val rootView = root ?: return
        val top = personal?.recycler ?: return
        val bottom = other?.recycler ?: return
        if (!editMode && top.visibility != View.INVISIBLE) applyStockVisibility()
        val rootPos = IntArray(2).also(rootView::getLocationInWindow)
        val topPos = IntArray(2).also(top::getLocationInWindow)
        val bottomPos = IntArray(2).also(bottom::getLocationInWindow)
        val left = topPos[0] - rootPos[0]
        val y = topPos[1] - rootPos[1]
        val width = top.width
        val height = bottomPos[1] + bottom.height - topPos[1]
        if (width <= 0 || height <= 0) return
        val params = grid.layoutParams as FrameLayout.LayoutParams
        if (params.width != width || params.height != height || params.leftMargin != left || params.topMargin != y) {
            params.width = width
            params.height = height
            params.leftMargin = left
            params.topMargin = y
            grid.layoutParams = params
            postRebuild()
        }
    }

    private fun postRebuild() {
        val grid = container ?: return
        if (rebuildPosted) return
        rebuildPosted = true
        grid.post {
            rebuildPosted = false
            safely { rebuild() }
        }
    }

    private fun rebuild() {
        if (editMode) return
        val grid = container ?: return
        val top = personal ?: return
        val bottom = other ?: return
        val metrics = cellMetrics(bottom.recycler) ?: return
        val entries = ArrayList<Triple<Area, Int, Any>>()
        for (area in listOf(top, bottom)) {
            val adapter = adapterOf(area) ?: continue
            val data = adapter.javaClass.findMethod("getDataList", 0)?.invoke(adapter) as? List<*> ?: continue
            data.forEachIndexed { index, gridData -> if (gridData != null && isRealItem(gridData)) entries += Triple(area, index, gridData) }
        }
        // The top area merges two columns into one cell (DataConvertorKt.mergeTwoCols): its sizes are in
        // half-width units, so a capsule is 1x1 there and 2x1 here (device test of 0.6: everything overlapped).
        val sizes = entries.map { (area, _, gridData) ->
            val span = spanOf(gridData)
            if (area === top) span.copy(cols = span.cols * 2) else span
        }
        val placements = GridPacker.pack(sizes, GridPacker.COLUMNS)
        val keep = HashSet<Long>()
        entries.forEachIndexed { order, (area, index, gridData) ->
            val adapter = adapterOf(area) ?: return@forEachIndexed
            val key = uniqueIdOf(gridData) xor (if (area === top) 0L else Long.MIN_VALUE)
            keep += key
            val item = items[key] ?: createItem(adapter, grid, index, key) ?: return@forEachIndexed
            items[key] = item
            bind(adapter, item.holder, index)
            val place = placements[order]
            val params = (item.view.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(0, 0)
            params.width = place.cols * metrics.cellWidth + (place.cols - 1) * metrics.hGap
            params.height = place.rows * metrics.cellHeight + (place.rows - 1) * metrics.vGap
            params.leftMargin = metrics.left + place.col * (metrics.cellWidth + metrics.hGap)
            params.topMargin = place.row * (metrics.cellHeight + metrics.vGap)
            if (item.view.parent == null) grid.addView(item.view, params) else item.view.layoutParams = params
        }
        val rowsUsed = placements.maxOfOrNull { it.row + it.rows } ?: 0
        val contentHeight = rowsUsed * (metrics.cellHeight + metrics.vGap)
        val gridParams = grid.layoutParams
        if (gridParams != null && gridParams.height != contentHeight) {
            gridParams.height = contentHeight
            grid.layoutParams = gridParams
        }
        val gone = items.keys.filter { it !in keep }
        gone.forEach { key ->
            val item = items.remove(key) ?: return@forEach
            setHolderListening(item.holder, false)
            grid.removeView(item.view)
        }
        items.values.forEach { setHolderListening(it.holder, listening) }
        applyStockVisibility()
        val summary = "${entries.size} items"
        if (summary == lastSummary) return
        lastSummary = summary
        diag("unified grid: ${entries.size} items, ${placements.maxOfOrNull { it.row + it.rows } ?: 0} rows, cell ${metrics.cellWidth}x${metrics.cellHeight}")
    }

    private fun createItem(adapter: Any, grid: ViewGroup, index: Int, key: Long): Item? {
        val viewType = adapter.javaClass.findMethod("getItemViewType", 1)?.invoke(adapter, index) as? Int ?: return null
        val create = adapter.javaClass.findMethod("onCreateViewHolder", 2) { it.parameterTypes[0] == ViewGroup::class.java }
            ?: return null
        val holder = create.invoke(adapter, grid, viewType) ?: return null
        val view = holder.javaClass.findField("itemView")?.get(holder) as? View ?: return null
        (view.parent as? ViewGroup)?.removeView(view)
        return Item(holder, view, key)
    }

    private fun bind(adapter: Any, holder: Any, index: Int) {
        val bind = adapter.javaClass.findMethod("onBindViewHolder", 2) { it.parameterTypes[0].isInstance(holder) && it.parameterTypes[1] == Int::class.javaPrimitiveType }
            ?: return
        bind.invoke(adapter, holder, index)
    }

    private fun updateListening(enabled: Boolean) {
        listening = enabled
        items.values.forEach { setHolderListening(it.holder, enabled) }
    }

    private fun setHolderListening(holder: Any, enabled: Boolean) {
        runCatching { holder.javaClass.findMethod("setListening", 1) { it.parameterTypes[0] == Boolean::class.javaPrimitiveType }?.invoke(holder, enabled) }
    }

    private class Metrics(val cellWidth: Int, val cellHeight: Int, val hGap: Int, val vGap: Int, val left: Int)

    /** Cell size of the lower tile area (its 1x1 cell is the grid unit; capsules are 2x1, media 2x2). */
    private fun cellMetrics(lower: ViewGroup): Metrics? {
        val grid = container ?: return null
        val manager = lower.javaClass.findMethod("getLayoutManager", 0)?.invoke(lower) ?: return null
        val config = manager.javaClass.findMethod("getLayoutConfig", 0)?.invoke(manager) ?: return null
        fun int(name: String) = config.javaClass.findMethod(name, 0)?.invoke(config) as? Int ?: 0
        val cellWidth = int("getCellWidth")
        val cellHeight = int("getCellHeight")
        if (cellWidth <= 0 || cellHeight <= 0) return null
        val hGap = int("getHorizontalSpace")
        val vGap = int("getVerticalSpace")
        val used = GridPacker.COLUMNS * cellWidth + (GridPacker.COLUMNS - 1) * hGap
        val left = ((scroller?.layoutParams?.width ?: used) - used).coerceAtLeast(0) / 2
        return Metrics(cellWidth, cellHeight, hGap, vGap, left)
    }

    private fun adapterOf(area: Area): Any? = area.component.javaClass.findMethod("getTileAdapter", 0)?.invoke(area.component)

    private fun isRealItem(gridData: Any): Boolean {
        val data = gridData.javaClass.findMethod("getData", 0)?.invoke(gridData) ?: return false
        val name = data.javaClass.name
        return !name.contains("Empty") && !name.contains("Preview")
    }

    private fun spanOf(gridData: Any): GridPacker.Span {
        val size = gridData.javaClass.findMethod("getSize", 0)?.invoke(gridData)
        val cols = size?.javaClass?.findMethod("getColSpan", 0)?.invoke(size) as? Int ?: 1
        val rows = size?.javaClass?.findMethod("getRowSpan", 0)?.invoke(size) as? Int ?: 1
        return GridPacker.Span(cols, rows)
    }

    private fun uniqueIdOf(gridData: Any): Long =
        gridData.javaClass.findMethod("getUniqueId", 0)?.invoke(gridData) as? Long ?: System.identityHashCode(gridData).toLong()

    private fun hookAfter(method: Method, block: (Any?) -> Unit) {
        xposed.hook(method.accessible()).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
            val result = chain.proceed()
            safely { block(chain.thisObject) }
            result
        }
    }

    private fun safely(block: () -> Unit) {
        runCatching(block).onFailure {
            if (!reportedFailure) {
                reportedFailure = true
                log(Log.WARN, "Unified grid step failed", it)
            }
        }
    }

    private fun diag(message: String) = log(Log.INFO, "[diag] $message")

    private fun log(priority: Int, message: String, error: Throwable? = null) {
        if (error == null) xposed.log(priority, QsFreeModule.TAG, message)
        else xposed.log(priority, QsFreeModule.TAG, message, error)
    }

    private companion object {
        const val ROOT_COMPONENT = "com.oplus.systemui.plugins.qs.OplusQSRootViewComponent"
        const val ROOT_VIEW = "com.oplus.systemui.plugins.qs.OplusQSRootView"
        const val PERSONAL = "com.oplus.systemui.plugins.qs.customize.component.OplusQSPersonalComponent"
        const val EDIT_ADAPTER = "com.oplus.systemui.plugins.qs.customize.view.EditTileAdapter"

        fun Method.accessible(): Method = apply { isAccessible = true }

        fun Class<*>.field(name: String) = getDeclaredField(name).apply { isAccessible = true }

        fun Class<*>.findField(name: String): java.lang.reflect.Field? {
            var type: Class<*>? = this
            while (type != null) {
                runCatching { return type.getDeclaredField(name).apply { isAccessible = true } }
                type = type.superclass
            }
            return null
        }

        fun Class<*>.findMethod(name: String, params: Int, filter: (Method) -> Boolean = { true }): Method? {
            var type: Class<*>? = this
            while (type != null) {
                type.declaredMethods.firstOrNull { it.name == name && it.parameterCount == params && !it.isBridge && filter(it) }
                    ?.let { return it.accessible() }
                type.declaredMethods.firstOrNull { it.name == name && it.parameterCount == params && filter(it) }
                    ?.let { return it.accessible() }
                type = type.superclass
            }
            return null
        }
    }
}
