package com.test.qsfree

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ScrollView
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

/**
 * The single Control Center box. The top (personal) area and the lower tile area are hidden and every item
 * of both is shown in one grid of our own (4 columns of the lower area's cell size). The views are the
 * stock ones: each item is created and bound by its own area's adapter, so tiles, media and sliders look
 * and behave as usual.
 *
 * Stage 2: in the stock edit mode (pencil) the grid is arranged in place: drag an item to move it, drag its
 * bottom-right grip to resize it; items it covers move to free cells. Places are saved per tile spec in
 * SystemUI's own preferences. The stock "+" and "Done" still add tiles and end editing.
 */
internal class UnifiedGrid(private val xposed: XposedInterface, private val loader: ClassLoader) {
    private class Area(val component: Any, val recycler: ViewGroup)

    private class Item(val holder: Any, val view: View, val key: Long, var spec: String = "", var topArea: Boolean = false)

    private var personal: Area? = null
    private var other: Area? = null
    private var root: ViewGroup? = null
    private var rootComponent: Any? = null
    private val hiddenReported = HashSet<String>()
    private var pageIndicator: View? = null
    private var container: ArrangeLayer? = null
    /** Scrolls the grid when it is taller than the space of the two stock areas. */
    private var scroller: ScrollView? = null
    private val items = LinkedHashMap<Long, Item>()
    private var editMode = false
    private var listening = false
    private var rebuildPosted = false
    private var reportedFailure = false
    private var lastSummary = ""
    /** Items in grid order with their places, as last laid out. */
    private var laidOut: List<Item> = emptyList()
    private var places: List<GridPacker.Place> = emptyList()
    private var metrics: Metrics? = null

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
        rootComponent = component
        personal = Area(personalComponent, personalView)
        other = Area(otherComponent, otherView)
        pageIndicator = runCatching { type.field("pageIndicatorParent").get(component) as? View }.getOrNull()
        val rootView = findRoot(personalView) ?: return
        root = rootView
        scroller?.let { (it.parent as? ViewGroup)?.removeView(it) }
        items.clear()
        val grid = ArrangeLayer(rootView.context).apply {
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
            if (!enabled) container?.finishGesture()
            applyStockVisibility()
            container?.invalidate()
            postRebuild()
        }
    }

    private fun applyStockVisibility() {
        val hideStock = container != null
        val stockVisibility = if (hideStock) View.INVISIBLE else View.VISIBLE
        personal?.recycler?.visibility = stockVisibility
        other?.recycler?.visibility = stockVisibility
        pageIndicator?.visibility = stockVisibility
        scroller?.let { grid ->
            if (!hideStock) grid.visibility = View.GONE
            else if (grid.visibility == View.GONE) grid.visibility = View.VISIBLE
        }
    }

    private fun followStockAreas() {
        val grid = scroller ?: return
        val rootView = root ?: return
        val top = personal?.recycler ?: return
        val bottom = other?.recycler ?: return
        if (top.visibility != View.INVISIBLE) applyStockVisibility()
        followExpansion(grid)
        keepItemsShown()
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

    /**
     * The stock panel fades and slides its items in as it is pulled down (and out as it closes); the grid
     * follows the panel's expansion so it does not stay on the home screen (device video of 0.9).
     */
    private fun followExpansion(grid: View) {
        val component = rootComponent ?: return
        val fraction = runCatching { component.javaClass.field("expandedFraction").getFloat(component) }.getOrNull() ?: return
        val f = fraction.coerceIn(0f, 1f)
        grid.alpha = f * f
        grid.translationY = -(1f - f) * grid.resources.displayMetrics.density * SLIDE_DP
        val shown = f > 0.01f
        if (grid.visibility == View.VISIBLE && !shown) grid.visibility = View.INVISIBLE
        else if (grid.visibility == View.INVISIBLE && shown) grid.visibility = View.VISIBLE
    }

    /** Stock code sometimes hides a holder's view (seen: the brightness/volume block vanished); show it again. */
    private fun keepItemsShown() {
        laidOut.forEach { item ->
            val v = item.view
            if (v.visibility != View.VISIBLE || v.alpha < 1f) {
                if (hiddenReported.add(item.spec)) diag("item ${item.spec} was hidden (visibility=${v.visibility}, alpha=${v.alpha}); shown again")
                v.visibility = View.VISIBLE
                v.alpha = 1f
            }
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
        val grid = container ?: return
        if (grid.dragging) return
        val top = personal ?: return
        val bottom = other ?: return
        val metrics = cellMetrics(bottom.recycler, top.recycler) ?: return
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
        val specs = entries.map { (area, _, gridData) -> specOf(gridData, area === top) }
        val saved = loadPlaces(grid.context)
        val placements = GridPacker.arrange(sizes, specs.map { saved[it] }, GridPacker.COLUMNS)
        this.metrics = metrics
        val order = ArrayList<Item>()
        val keep = HashSet<Long>()
        entries.forEachIndexed { _, (area, index, gridData) ->
            val adapter = adapterOf(area) ?: return@forEachIndexed
            val key = uniqueIdOf(gridData) xor (if (area === top) 0L else Long.MIN_VALUE)
            keep += key
            val item = items[key] ?: createItem(adapter, grid, index, key) ?: return@forEachIndexed
            items[key] = item
            item.spec = specs[order.size]
            item.topArea = area === top
            bind(adapter, item.holder, index)
            order += item
        }
        laidOut = order
        places = placements.take(order.size)
        applyPlaces()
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

    /** Lays [laidOut] out at [places] and sizes the grid to its rows (plus one free row while arranging). */
    private fun applyPlaces() {
        val grid = container ?: return
        val m = metrics ?: return
        val rows = rowLayout(places, m)
        laidOut.forEachIndexed { i, item ->
            val place = places.getOrNull(i) ?: return@forEachIndexed
            val params = (item.view.layoutParams as? FrameLayout.LayoutParams) ?: FrameLayout.LayoutParams(0, 0)
            params.width = place.cols * m.cellWidth + (place.cols - 1) * m.hGap
            params.height = rows.span(place.row, place.rows)
            params.leftMargin = m.left + place.col * (m.cellWidth + m.hGap)
            params.topMargin = rows.top(place.row)
            if (item.view.parent == null) grid.addView(item.view, params) else item.view.layoutParams = params
        }
        val contentHeight = rows.totalHeight + m.vGap
        val gridParams = grid.layoutParams
        if (gridParams != null && gridParams.height != contentHeight) {
            gridParams.height = contentHeight
            grid.layoutParams = gridParams
        }
        grid.invalidate()
    }

    private fun loadPlaces(context: Context): Map<String, GridPacker.Place> =
        runCatching { prefs(context).all }.getOrNull().orEmpty().mapNotNull { (key, value) ->
            val parts = (value as? String)?.split(',')?.mapNotNull { it.toIntOrNull() } ?: return@mapNotNull null
            if (parts.size != 4) null else key to GridPacker.Place(parts[0], parts[1], parts[2], parts[3])
        }.toMap()

    private fun savePlaces(context: Context) {
        val editor = prefs(context).edit().clear()
        laidOut.forEachIndexed { i, item ->
            val p = places.getOrNull(i) ?: return@forEachIndexed
            if (item.spec.isNotEmpty()) editor.putString(item.spec, "${p.col},${p.row},${p.cols},${p.rows}")
        }
        editor.apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(LAYOUT_PREFS, Context.MODE_PRIVATE)

    /** Stable key of an item across sessions: the tile spec, or the kind of a media / slider block. */
    private fun specOf(gridData: Any, topArea: Boolean): String {
        val data = gridData.javaClass.findMethod("getData", 0)?.invoke(gridData) ?: return ""
        val spec = runCatching { data.javaClass.findMethod("getSpec", 0)?.invoke(data) as? String }.getOrNull()
        return spec ?: ((if (topArea) "top:" else "low:") + data.javaClass.simpleName)
    }

    /**
     * The grid itself. While arranging (stock edit mode) it takes drags: on an item's body to move it, on its
     * bottom-right grip to resize it; taps still reach the item (the stock remove button).
     */
    private inner class ArrangeLayer(context: Context) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val gripSize = (context.resources.displayMetrics.density * GRIP_DP).toInt()
        private val density = context.resources.displayMetrics.density
        private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE6FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3 * density
            strokeCap = Paint.Cap.ROUND
        }
        private var target = -1
        private var resizing = false
        private var downX = 0f
        private var downY = 0f
        private var startPlaces: List<GridPacker.Place> = emptyList()
        private var startRows: RowLayout? = null
        var dragging = false
            private set

        init {
            setWillNotDraw(false)
        }

        fun finishGesture() {
            if (dragging) savePlaces(context)
            dragging = false
            target = -1
        }

        private fun hit(x: Float, y: Float): Int = laidOut.indexOfFirst { item ->
            x >= item.view.left && x < item.view.right && y >= item.view.top && y < item.view.bottom
        }

        private fun onGrip(index: Int, x: Float, y: Float): Boolean {
            val (right, bottom) = gripCorner(index) ?: return false
            return x >= right - gripSize && x <= right + gripSize / 2 && y >= bottom - gripSize && y <= bottom + gripSize / 2
        }

        /**
         * Bottom-right corner of an item's visible shape: a round 1x1 tile's circle (as wide as a capsule is
         * tall, at the top of its cell above the label), otherwise the item's own box.
         */
        fun gripCorner(index: Int): Pair<Float, Float>? {
            val item = laidOut.getOrNull(index) ?: return null
            val place = places.getOrNull(index) ?: return null
            val v = item.view
            val m = metrics ?: return null
            if (!item.topArea && place.cols == 1 && place.rows == 1) {
                val d = m.topCellHeight.toFloat().coerceAtMost(v.width.toFloat())
                val cx = (v.left + v.right) / 2f
                val r = d / 2f
                // The point of the circle at 45 degrees, where the stock handle sits.
                return Pair(cx + r * 0.7071f, v.top + r + r * 0.7071f)
            }
            return Pair(v.right.toFloat(), v.bottom.toFloat())
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            if (!editMode) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    target = hit(ev.x, ev.y)
                    resizing = target >= 0 && onGrip(target, ev.x, ev.y)
                    downX = ev.x
                    downY = ev.y
                    startPlaces = places
                    startRows = metrics?.let { rowLayout(places, it) }
                    dragging = false
                    if (resizing) startDrag()
                    return resizing
                }
                MotionEvent.ACTION_MOVE -> if (target >= 0 && (Math.abs(ev.x - downX) > slop || Math.abs(ev.y - downY) > slop)) {
                    startDrag()
                    return true
                }
            }
            return false
        }

        private fun startDrag() {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (!editMode || target < 0) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> safely { dragTo(ev.x - downX, ev.y - downY) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> safely { finishGesture() }
            }
            return true
        }

        private fun dragTo(dx: Float, dy: Float) {
            val m = metrics ?: return
            val start = startPlaces.getOrNull(target) ?: return
            val pitchX = (m.cellWidth + m.hGap).toFloat()
            val rows = startRows ?: return
            val wanted = if (resizing) {
                val bottom = rows.top(start.row) + rows.span(start.row, start.rows) + Math.round(dy)
                start.copy(
                    cols = (start.cols + Math.round(dx / pitchX)).coerceIn(1, GridPacker.COLUMNS - start.col),
                    rows = (rows.rowNearestBottom(bottom, start.row) - start.row + 1).coerceIn(1, MAX_ROWS_PER_ITEM),
                )
            } else {
                start.copy(
                    col = (start.col + Math.round(dx / pitchX)).coerceIn(0, GridPacker.COLUMNS - start.cols),
                    row = rows.rowNearestTop(rows.top(start.row) + Math.round(dy)),
                )
            }
            if (wanted == places.getOrNull(target)) return
            val moved = GridPacker.relocate(startPlaces, target, wanted, GridPacker.COLUMNS) ?: return
            places = moved
            applyPlaces()
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (!editMode) return
            // A short corner arc inside each item's bottom-right corner, like the stock resize handle.
            val inset = 10 * density
            val size = 18 * density
            laidOut.indices.forEach { index ->
                val (cornerX, cornerY) = gripCorner(index) ?: return@forEach
                val round = !laidOut[index].topArea && places.getOrNull(index)?.let { it.cols == 1 && it.rows == 1 } == true
                val right = if (round) cornerX + size * 0.3f else cornerX - inset
                val bottom = if (round) cornerY + size * 0.3f else cornerY - inset
                canvas.drawArc(right - 2 * size, bottom - 2 * size, right, bottom, 0f, 90f, false, gripPaint)
            }
        }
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

    private class Metrics(val cellWidth: Int, val cellHeight: Int, val topCellHeight: Int, val hGap: Int, val vGap: Int, val left: Int)

    /** Cell size of the lower tile area (its 1x1 cell is the grid unit; capsules are 2x1, media 2x2). */
    private fun cellMetrics(lower: ViewGroup, upper: ViewGroup): Metrics? {
        val config = layoutConfigOf(lower) ?: return null
        fun int(name: String, source: Any = config) = source.javaClass.findMethod(name, 0)?.invoke(source) as? Int ?: 0
        // The top area's cell is a capsule row: shorter than a round tile with its label.
        val topCellHeight = layoutConfigOf(upper)?.let { int("getCellHeight", it) }?.takeIf { it > 0 }
        val cellWidth = int("getCellWidth")
        val cellHeight = int("getCellHeight")
        if (cellWidth <= 0 || cellHeight <= 0) return null
        val hGap = int("getHorizontalSpace")
        val vGap = int("getVerticalSpace")
        val used = GridPacker.COLUMNS * cellWidth + (GridPacker.COLUMNS - 1) * hGap
        val left = ((scroller?.layoutParams?.width ?: used) - used).coerceAtLeast(0) / 2
        return Metrics(cellWidth, cellHeight, topCellHeight ?: cellHeight, hGap, vGap, left)
    }

    private fun layoutConfigOf(recycler: ViewGroup): Any? {
        val manager = recycler.javaClass.findMethod("getLayoutManager", 0)?.invoke(recycler) ?: return null
        return manager.javaClass.findMethod("getLayoutConfig", 0)?.invoke(manager)
    }

    private fun rowLayout(at: List<GridPacker.Place>, m: Metrics) = RowLayout(
        places = at,
        unitHeights = laidOut.map { if (it.topArea) m.topCellHeight else m.cellHeight },
        defaultHeight = m.cellHeight,
        gap = m.vGap,
        extraRows = if (editMode) 1 else 0,
    )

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
        const val LAYOUT_PREFS = "qsfree_layout"
        const val GRIP_DP = 40f
        const val SLIDE_DP = 40f
        const val MAX_ROWS_PER_ITEM = 6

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
