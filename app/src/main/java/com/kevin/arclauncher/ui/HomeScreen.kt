package com.kevin.arclauncher.ui

import android.appwidget.AppWidgetHostView
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kevin.arclauncher.LauncherActions
import com.kevin.arclauncher.LauncherViewModel
import com.kevin.arclauncher.data.AppEntry
import com.kevin.arclauncher.data.GRID_COLUMNS_RANGE
import com.kevin.arclauncher.data.GRID_ROWS_RANGE
import com.kevin.arclauncher.data.defaultGridFor
import com.kevin.arclauncher.data.dockCapacity
import com.kevin.arclauncher.data.HomeItem
import com.kevin.arclauncher.data.HomePage
import com.kevin.arclauncher.data.LauncherLayout
import com.kevin.arclauncher.data.Placed
import com.kevin.arclauncher.data.cellKey
import com.kevin.arclauncher.data.placeItems
import com.kevin.arclauncher.data.IconPack
import com.kevin.arclauncher.data.rowsFor
import com.kevin.arclauncher.widgets.LongPressWidgetView
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** Rough height of one grid row in dp, used to size new widgets from their minHeight. */
const val WIDGET_ROW_HEIGHT_DP = 96f

private val TextShadow = Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 2f), 8f)

/** What a tile needs to offer "Move to previous / next page". */
private class PageMover(val page: Int, val pageCount: Int, val move: (HomeItem, Int) -> Unit)

/** Where an app dragged out of the drawer can land, in root coordinates. */
class HomeDropTargets {
    val pageGrids = mutableStateMapOf<Int, Rect>()
    var dock by mutableStateOf<Rect?>(null)
}

/** Callbacks a movable tile reports its drag through, in px. */
private class DragCallbacks(val start: () -> Unit, val move: (Offset) -> Unit, val end: () -> Unit)

@Composable
fun HomeScreen(
    layout: LauncherLayout,
    appsByKey: Map<String, AppEntry>,
    viewModel: LauncherViewModel,
    actions: LauncherActions,
    pagerState: PagerState,
    dropTargets: HomeDropTargets,
    onOpenDrawer: (focusSearch: Boolean) -> Unit,
    onOpenFolder: (String) -> Unit,
    onAddWidget: (page: Int) -> Unit,
) {
    var iconPackDialog by remember { mutableStateOf(false) }
    var gridDialog by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    var backgroundMenuAt by remember { mutableStateOf<Offset?>(null) }
    var confirmRemovePage by remember { mutableStateOf<Int?>(null) }
    var dragActive by remember { mutableStateOf(false) }
    // On-screen bounds of every home item (by cellKey), so the background long-press and the
    // swipe detector can tell items apart from empty space.
    val itemBounds = remember { mutableStateMapOf<String, Rect>() }
    fun onItem(at: Offset) = itemBounds.values.any { it.contains(at) }
    fun onWidget(at: Offset) = itemBounds.any { (k, r) -> k.startsWith("widget:") && r.contains(at) }

    val dockApps = remember(layout.dock, appsByKey) { layout.dock.mapNotNull(appsByKey::get) }
    val pageCount = layout.pages.size

    // After "Add page", jump to it once the pager has measured the new page count.
    var scrollToPage by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(scrollToPage, pageCount) {
        val target = scrollToPage ?: return@LaunchedEffect
        if (target < pageCount) {
            withFrameNanos { }
            pagerState.animateScrollToPage(target)
            scrollToPage = null
        }
    }
    fun addPageRight(page: Int) {
        viewModel.addPage(page)
        scrollToPage = page + 1
    }
    fun addPageLeft(page: Int) {
        // The new page takes this index, so the pager is already showing it.
        viewModel.insertPage(page)
    }

    Box(
        Modifier
            .fillMaxSize()
            .verticalSwipe(
                canSwipeUp = { true },
                canSwipeDown = { true },
                onSwipeUp = { onOpenDrawer(false) },
                onSwipeDown = actions::expandNotifications,
                ignoreAt = ::onWidget,
                cancelIf = { dragActive },
            )
            .pointerInput(Unit) {
                detectTapGestures(onLongPress = {
                    if (onItem(it)) return@detectTapGestures
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    backgroundMenuAt = it
                })
            },
    ) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.weight(1f),
                key = { it },
                userScrollEnabled = !dragActive,
            ) { index ->
                HomePageContent(
                    index = index,
                    page = layout.pages.getOrElse(index) { HomePage() },
                    layout = layout,
                    appsByKey = appsByKey,
                    viewModel = viewModel,
                    actions = actions,
                    mover = PageMover(index, pageCount) { item, to -> viewModel.moveToPage(item, index, to) },
                    itemBounds = itemBounds,
                    onGridBounds = { dropTargets.pageGrids[index] = it },
                    onDragActive = { dragActive = it },
                    onOpenDrawer = onOpenDrawer,
                    onOpenFolder = onOpenFolder,
                )
            }
            if (pageCount > 1) PageIndicator(pageCount, pagerState.currentPage)
            DrawerHandle(onClick = { onOpenDrawer(false) })
            Dock(
                dockApps, layout, viewModel, actions,
                onBounds = { dropTargets.dock = it; itemBounds["ui:dock"] = it },
                onDragActive = { dragActive = it },
            )
        }

        backgroundMenuAt?.let { at ->
            val page = pagerState.currentPage
            fun close() { backgroundMenuAt = null }
            Box(Modifier.offset { IntOffset(at.x.toInt(), at.y.toInt()) }.size(1.dp)) {
                DropdownMenu(expanded = true, onDismissRequest = ::close) {
                    DropdownMenuItem(text = { Text("Add widget") }, onClick = { close(); onAddWidget(page) })
                    DropdownMenuItem(text = { Text("Add page to the left") }, onClick = { close(); addPageLeft(page) })
                    DropdownMenuItem(text = { Text("Add page to the right") }, onClick = { close(); addPageRight(page) })
                    if (page != layout.homePage) {
                        DropdownMenuItem(text = { Text("Make this the home page") }, onClick = { close(); viewModel.setHomePage(page) })
                    }
                    if (pageCount > 1) {
                        DropdownMenuItem(text = { Text("Remove this page") }, onClick = {
                            close()
                            if (layout.pages.getOrNull(page)?.items.isNullOrEmpty()) viewModel.removePage(page) else confirmRemovePage = page
                        })
                    }
                    DropdownMenuItem(
                        text = { Text(if (layout.showClock) "Hide clock" else "Show clock") },
                        onClick = { close(); viewModel.setClockVisible(!layout.showClock) },
                    )
                    DropdownMenuItem(
                        text = { Text(if (layout.showSearchBar) "Hide search bar" else "Show search bar") },
                        onClick = { close(); viewModel.setSearchBarVisible(!layout.showSearchBar) },
                    )
                    DropdownMenuItem(text = { Text("Home screen grid") }, onClick = { close(); gridDialog = true })
                    DropdownMenuItem(text = { Text("Icon pack") }, onClick = { close(); iconPackDialog = true })
                    DropdownMenuItem(text = { Text("Wallpaper") }, onClick = { close(); actions.openWallpaperPicker() })
                    DropdownMenuItem(text = { Text("All apps") }, onClick = { close(); onOpenDrawer(false) })
                }
            }
        }
    }

    if (gridDialog) {
        GridDialog(
            columns = layout.columns,
            rows = layout.rows,
            onDismiss = { gridDialog = false },
            onConfirm = { c, r -> gridDialog = false; viewModel.setGrid(c, r) },
        )
    }

    if (iconPackDialog) {
        IconPackDialog(current = layout.iconPack, onDismiss = { iconPackDialog = false }, onPick = { iconPackDialog = false; viewModel.setIconPack(it) })
    }

    confirmRemovePage?.let { page ->
        AlertDialog(
            onDismissRequest = { confirmRemovePage = null },
            title = { Text("Remove this page?") },
            text = { Text("Its apps and folders stay in the app drawer. Widgets on it are removed.") },
            confirmButton = { TextButton(onClick = { confirmRemovePage = null; viewModel.removePage(page) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemovePage = null }) { Text("Cancel") } },
        )
    }
}

/** The item being dragged on a page: where it started and how far the finger has moved (px). */
private data class Drag(val placed: Placed, val offset: Offset)

@Composable
private fun HomePageContent(
    index: Int,
    page: HomePage,
    layout: LauncherLayout,
    appsByKey: Map<String, AppEntry>,
    viewModel: LauncherViewModel,
    actions: LauncherActions,
    mover: PageMover,
    itemBounds: SnapshotStateMap<String, Rect>,
    onGridBounds: (Rect) -> Unit,
    onDragActive: (Boolean) -> Unit,
    onOpenDrawer: (Boolean) -> Unit,
    onOpenFolder: (String) -> Unit,
) {
    val rows = layout.rowsFor(index)
    val columns = layout.columns
    // Hide items whose app is gone (uninstalled, or a paused work profile) without freeing their cell.
    val placed = remember(page, layout.folders, appsByKey) {
        placeItems(page.items, page.cells, columns, rows).first.filter { p ->
            when (val item = p.item) {
                is HomeItem.App -> item.key in appsByKey
                is HomeItem.FolderRef -> layout.folders[item.id]?.apps?.any { it in appsByKey } == true
                is HomeItem.Widget -> true
            }
        }
    }
    var drag by remember { mutableStateOf<Drag?>(null) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val baseIcon = LocalIconSize.current

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        if (index == layout.homePage && (layout.showClock || layout.showSearchBar)) {
            // Registered as items so a long-press on them isn't also taken as a long-press on the page.
            val clock = @Composable {
                Box(Modifier.onGloballyPositioned { itemBounds["ui:clock"] = it.boundsInRoot() }) {
                    ClockGlance(
                        compact = landscape,
                        onClick = actions::openClock,
                        onRemove = { viewModel.setClockVisible(false) },
                        onEasterEgg = { actions.toast(viewModel.toggleBearIcons()) },
                    )
                }
                DisposableEffect(Unit) { onDispose { itemBounds.remove("ui:clock") } }
            }
            val search = @Composable { modifier: Modifier ->
                Box(modifier.onGloballyPositioned { itemBounds["ui:search"] = it.boundsInRoot() }) {
                    SearchPill(onClick = { onOpenDrawer(true) }, onRemove = { viewModel.setSearchBarVisible(false) })
                }
                DisposableEffect(Unit) { onDispose { itemBounds.remove("ui:search") } }
            }
            if (landscape) {
                // Landscape is short on height: clock and search share one row.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    if (layout.showClock) clock()
                    Spacer(Modifier.weight(1f))
                    if (layout.showSearchBar) search(Modifier.widthIn(max = 420.dp).padding(bottom = 8.dp))
                }
            } else {
                if (layout.showClock) clock()
                if (layout.showSearchBar) search(Modifier.widthIn(max = 560.dp).align(Alignment.CenterHorizontally))
            }
            Spacer(Modifier.height(if (landscape) 4.dp else 12.dp))
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { onGridBounds(it.boundsInRoot()) }) {
            val cellW = maxWidth / columns
            val cellH = maxHeight / rows
            // Shrink icons when cells are too short for icon + label (e.g. a tablet in landscape).
            val iconSize = minOf(baseIcon, cellH - 40.dp, cellW - 12.dp).coerceAtLeast(32.dp)
            val density = LocalDensity.current
            val cellWpx = with(density) { cellW.toPx() }
            val cellHpx = with(density) { cellH.toPx() }

            fun targetOf(d: Drag): Pair<Int, Int> {
                val x = ((d.placed.x * cellWpx + d.offset.x) / cellWpx).roundToInt().coerceIn(0, columns - d.placed.w)
                val y = ((d.placed.y * cellHpx + d.offset.y) / cellHpx).roundToInt().coerceIn(0, rows - d.placed.h)
                return x to y
            }

            fun drop(d: Drag) {
                val (tx, ty) = targetOf(d)
                if (tx == d.placed.x && ty == d.placed.y) return
                val dragged = d.placed.item
                val occupant = placed.firstOrNull { it.item != dragged && it.covers(tx, ty) }?.item
                when {
                    dragged is HomeItem.App && occupant is HomeItem.App && d.placed.w == 1 ->
                        viewModel.dropOnApp(index, occupant, dragged)
                    dragged is HomeItem.App && occupant is HomeItem.FolderRef ->
                        viewModel.addToFolder(occupant.id, dragged.key, index)
                    !viewModel.moveItem(index, dragged, tx, ty) -> actions.toast("No room there")
                }
            }

            fun callbacksFor(p: Placed) = DragCallbacks(
                start = { drag = Drag(p, Offset.Zero); onDragActive(true) },
                move = { delta -> drag = drag?.let { it.copy(offset = it.offset + delta) } },
                end = {
                    drag?.let(::drop)
                    drag = null
                    onDragActive(false)
                },
            )

            if (placed.isEmpty()) {
                Text(
                    if (index == layout.homePage) "Swipe up for all apps.\nLong-press and drag apps from there to here."
                    else "Empty page.\nLong-press here to add a widget.",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium.copy(color = Color.White.copy(alpha = 0.75f), shadow = TextShadow),
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            CompositionLocalProvider(LocalIconSize provides iconSize) {
            placed.forEach { p ->
                key(p.item.cellKey) {
                    val itemKey = p.item.cellKey
                    DisposableEffect(itemKey) { onDispose { itemBounds.remove(itemKey) } }
                    Box(
                        Modifier
                            .offset(cellW * p.x, cellH * p.y)
                            .size(cellW * p.w, cellH * p.h)
                            .onGloballyPositioned { itemBounds[itemKey] = it.boundsInRoot() }
                            .alpha(if (drag?.placed?.item == p.item) 0.25f else 1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        val callbacks = callbacksFor(p)
                        when (val item = p.item) {
                            is HomeItem.App -> appsByKey[item.key]?.let { HomeAppTile(item, it, viewModel, actions, mover, callbacks) }
                            is HomeItem.FolderRef -> layout.folders[item.id]?.let { folder ->
                                HomeFolderTile(item, folder.name, folder.apps.mapNotNull(appsByKey::get), viewModel, mover, callbacks) { onOpenFolder(folder.id) }
                            }
                            is HomeItem.Widget -> HomeWidget(item, columns, rows, viewModel, mover, callbacks)
                        }
                    }
                }
            }

            drag?.let { d ->
                val (tx, ty) = targetOf(d)
                // Drop target outline.
                Box(
                    Modifier
                        .offset(cellW * tx, cellH * ty)
                        .size(cellW * d.placed.w, cellH * d.placed.h)
                        .padding(4.dp)
                        .border(2.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(18.dp)),
                )
                // The item under the finger.
                Box(
                    Modifier
                        .offset { IntOffset((d.placed.x * cellWpx + d.offset.x).roundToInt(), (d.placed.y * cellHpx + d.offset.y).roundToInt()) }
                        .size(cellW * d.placed.w, cellH * d.placed.h)
                        .graphicsLayer { scaleX = 1.08f; scaleY = 1.08f },
                    contentAlignment = Alignment.Center,
                ) {
                    when (val item = d.placed.item) {
                        is HomeItem.App -> appsByKey[item.key]?.let { AppIconImage(it) }
                        is HomeItem.FolderRef -> layout.folders[item.id]?.let { f -> FolderIcon(f.apps.mapNotNull(appsByKey::get)) }
                        is HomeItem.Widget -> Box(
                            Modifier.fillMaxSize().padding(4.dp).clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.25f)),
                        )
                    }
                }
            }
            } // CompositionLocalProvider
        }
    }
}

@Composable
fun IconMenuItems(key: String, viewModel: LauncherViewModel, actions: LauncherActions, close: () -> Unit) {
    DropdownMenuItem(text = { Text("Change icon") }, onClick = { close(); actions.pickIcon(key) })
    if (key in viewModel.layout.value.customIcons) {
        DropdownMenuItem(text = { Text("Reset icon") }, onClick = { close(); viewModel.resetIcon(key) })
    }
}

@Composable
private fun IconPackDialog(current: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val context = LocalContext.current
    val packs = remember { IconPack.installed(context) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Icon pack") },
        text = {
            Column {
                if (packs.none { it.first != context.packageName }) {
                    Text("Want more? Get an icon pack from the Play Store (search \"icon pack\"), then pick it here.")
                }
                TextButton(onClick = { onPick(null) }) { Text(if (current == null) "✓ App icons (default)" else "App icons (default)") }
                packs.forEach { (pkg, label) ->
                    TextButton(onClick = { onPick(pkg) }) { Text(if (pkg == current) "✓ $label" else label) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun MoveMenuItems(item: HomeItem, mover: PageMover, close: () -> Unit) {
    if (mover.page > 0) {
        DropdownMenuItem(text = { Text("Move to previous page") }, onClick = { close(); mover.move(item, mover.page - 1) })
    }
    if (mover.page < mover.pageCount - 1) {
        DropdownMenuItem(text = { Text("Move to next page") }, onClick = { close(); mover.move(item, mover.page + 1) })
    }
}

@Composable
private fun HomeAppTile(
    item: HomeItem.App,
    app: AppEntry,
    viewModel: LauncherViewModel,
    actions: LauncherActions,
    mover: PageMover,
    drag: DragCallbacks,
) {
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    AppTile(
        label = app.label,
        onClick = { actions.launch(app) },
        onLongClick = { menu = true },
        icon = { AppIconImage(app) },
        gestures = Modifier.homeItemGestures(
            label = app.label,
            onTap = { actions.launch(app) },
            onLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
            onDragStart = { _ -> menu = false; drag.start() },
            onDrag = drag.move,
            onDragEnd = drag.end,
        ),
        menu = {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Remove from home") }, onClick = { menu = false; viewModel.removeFromHome(item) })
                DropdownMenuItem(text = { Text("Move to dock") }, onClick = {
                    menu = false
                    if (!viewModel.moveToDock(item)) actions.toast("Dock is full")
                })
                MoveMenuItems(item, mover) { menu = false }
                IconMenuItems(app.key, viewModel, actions) { menu = false }
                DropdownMenuItem(text = { Text("App info") }, onClick = { menu = false; actions.appInfo(listOf(app)) })
                DropdownMenuItem(text = { Text("Uninstall") }, onClick = { menu = false; actions.uninstall(listOf(app)) })
            }
        },
    )
}

@Composable
private fun HomeFolderTile(
    item: HomeItem.FolderRef,
    name: String,
    apps: List<AppEntry>,
    viewModel: LauncherViewModel,
    mover: PageMover,
    drag: DragCallbacks,
    onOpen: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    AppTile(
        label = name,
        onClick = onOpen,
        onLongClick = { menu = true },
        icon = { FolderIcon(apps) },
        gestures = Modifier.homeItemGestures(
            label = name,
            onTap = onOpen,
            onLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
            onDragStart = { _ -> menu = false; drag.start() },
            onDrag = drag.move,
            onDragEnd = drag.end,
        ),
        menu = {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Open / rename") }, onClick = { menu = false; onOpen() })
                DropdownMenuItem(text = { Text("Ungroup") }, onClick = { menu = false; viewModel.ungroup(item.id) })
                MoveMenuItems(item, mover) { menu = false }
                DropdownMenuItem(text = { Text("Remove from home") }, onClick = { menu = false; viewModel.removeFromHome(item) })
            }
        },
    )
}

/** Tells the widget its real size in dp so it can pick the right layout. */
private fun AppWidgetHostView.reportSizeDp(width: Float, height: Float) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        updateAppWidgetSize(Bundle(), listOf(SizeF(width, height)))
    } else {
        @Suppress("DEPRECATION")
        updateAppWidgetSize(null, width.toInt(), height.toInt(), width.toInt(), height.toInt())
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeWidget(
    widget: HomeItem.Widget,
    columns: Int,
    rows: Int,
    viewModel: LauncherViewModel,
    mover: PageMover,
    drag: DragCallbacks,
) {
    val info = remember(widget.id) { viewModel.appWidgetInfo(widget.id) }
    val density = LocalDensity.current
    var menu by remember { mutableStateOf(false) }
    var resizing by remember { mutableStateOf(false) }
    var hostView by remember { mutableStateOf<LongPressWidgetView?>(null) }
    var sizePx by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(hostView, sizePx) {
        val view = hostView ?: return@LaunchedEffect
        if (sizePx != IntSize.Zero) with(density) { view.reportSizeDp(sizePx.width.toDp().value, sizePx.height.toDp().value) }
    }

    Box(Modifier.fillMaxSize().padding(4.dp).onGloballyPositioned { sizePx = it.size }) {
        if (info == null) {
            // Provider uninstalled or its profile is paused.
            Box(
                Modifier.fillMaxSize().clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.35f))
                    .combinedClickable(onClick = {}, onLongClick = { menu = true }),
                contentAlignment = Alignment.Center,
            ) { Text("Widget unavailable", color = Color.White) }
        } else {
            AndroidView(
                factory = { context ->
                    (viewModel.widgetHost.createView(context, widget.id, info) as LongPressWidgetView).also { hostView = it }
                },
                update = { view ->
                    view.onLongPress = { menu = true }
                    view.onDragStart = { menu = false; drag.start() }
                    view.onDrag = { dx, dy -> drag.move(Offset(dx, dy)) }
                    view.onDragEnd = drag.end
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Resize") }, onClick = { menu = false; resizing = true })
            MoveMenuItems(widget, mover) { menu = false }
            DropdownMenuItem(text = { Text("Remove widget") }, onClick = { menu = false; viewModel.removeWidget(widget.id) })
        }
    }

    if (resizing) {
        ResizeDialog(
            spanX = widget.spanX.coerceAtMost(columns),
            spanY = widget.spanY.coerceAtMost(rows),
            maxX = columns,
            maxY = rows,
            onDismiss = { resizing = false },
            onConfirm = { x, y -> resizing = false; viewModel.resizeWidget(widget.id, x, y) },
        )
    }
}

@Composable
private fun ResizeDialog(spanX: Int, spanY: Int, maxX: Int, maxY: Int, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    var x by remember { mutableStateOf(spanX) }
    var y by remember { mutableStateOf(spanY) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Resize widget") },
        text = {
            Column {
                Stepper("Width", x, 1..maxX) { x = it }
                Stepper("Height", y, 1..maxY) { y = it }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(x, y) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun GridDialog(columns: Int, rows: Int, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    var c by remember { mutableStateOf(columns) }
    var r by remember { mutableStateOf(rows) }
    val (suggestedC, suggestedR) = defaultGridFor(LocalConfiguration.current.smallestScreenWidthDp)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Home screen grid") },
        text = {
            Column {
                Stepper("Columns", c, GRID_COLUMNS_RANGE) { c = it }
                Stepper("Rows", r, GRID_ROWS_RANGE) { r = it }
                Text(
                    "Suggested for this screen: $suggestedC × $suggestedR. Icons keep their spot when it still fits; " +
                        "anything that doesn't moves to a free cell or the next page.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                if (c != suggestedC || r != suggestedR) {
                    TextButton(onClick = { c = suggestedC; r = suggestedR }) { Text("Use suggested") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(c, r) }) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Stepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f))
        TextButton(onClick = { onChange(value - 1) }, enabled = value > range.first) { Text("−", fontSize = 22.sp) }
        Text("$value", fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp), textAlign = TextAlign.Center)
        TextButton(onClick = { onChange(value + 1) }, enabled = value < range.last) { Text("+", fontSize = 22.sp) }
    }
}

@Composable
private fun PageIndicator(count: Int, current: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.Center) {
        repeat(count) { i ->
            Box(
                Modifier.padding(horizontal = 4.dp).size(if (i == current) 8.dp else 6.dp).clip(CircleShape)
                    .background(Color.White.copy(alpha = if (i == current) 1f else 0.45f)),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClockGlance(compact: Boolean, onClick: () -> Unit, onRemove: () -> Unit, onEasterEgg: () -> Unit) {
    // Tapping the date 5 times in a row (within 2 s) toggles the hidden bear icons.
    var dateTaps by remember { mutableStateOf(0) }
    var firstTapAt by remember { mutableLongStateOf(0L) }
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Tick on each minute boundary, only while the launcher is visible.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(60_000 - now % 60_000)
            }
        }
    }
    val dateTime = remember(now) { LocalDateTime.now() }
    val is24h = android.text.format.DateFormat.is24HourFormat(context)
    val time = dateTime.format(DateTimeFormatter.ofPattern(if (is24h) "HH:mm" else "h:mm"))
    val date = dateTime.format(DateTimeFormatter.ofPattern("EEEE, MMMM d"))

    Box {
        Column(
            Modifier
                .padding(top = if (compact) 4.dp else 24.dp, start = 8.dp)
                .clip(RoundedCornerShape(12.dp))
                .combinedClickable(onClick = onClick, onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true })
                .padding(8.dp),
        ) {
            val timeStyle = if (compact) MaterialTheme.typography.displayMedium else MaterialTheme.typography.displayLarge
            Text(time, style = timeStyle.copy(color = Color.White, fontWeight = FontWeight.Light, shadow = TextShadow))
            Text(
                date,
                style = MaterialTheme.typography.titleMedium.copy(color = Color.White, shadow = TextShadow),
                modifier = Modifier.pointerInput(Unit) {
                    detectTapGestures {
                        val now = System.currentTimeMillis()
                        if (now - firstTapAt > 2_000) { firstTapAt = now; dateTaps = 0 }
                        if (++dateTaps == 5) { dateTaps = 0; onEasterEgg() }
                    }
                },
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Remove clock") }, onClick = { menu = false; onRemove() })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchPill(onClick: () -> Unit, onRemove: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .padding(top = 12.dp)
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color.White.copy(alpha = 0.18f))
                .combinedClickable(onClick = onClick, onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true })
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Search, contentDescription = null, tint = Color.White)
            Spacer(Modifier.width(12.dp))
            Text("Search apps", color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Remove search bar") }, onClick = { menu = false; onRemove() })
        }
    }
}

@Composable
private fun DrawerHandle(onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Icon(
            Icons.Default.KeyboardArrowUp,
            contentDescription = "All apps",
            tint = Color.White,
            modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 2.dp).size(28.dp),
        )
    }
}

/**
 * The dock. Long-press an icon for its menu; long-press and drag sideways to reorder.
 * While dragging, the icon stays dimmed in place and a copy follows the finger.
 */
@Composable
private fun Dock(
    apps: List<AppEntry>,
    layout: LauncherLayout,
    viewModel: LauncherViewModel,
    actions: LauncherActions,
    onBounds: (Rect) -> Unit,
    onDragActive: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(0f) }
    var slotWidthPx by remember { mutableStateOf(1f) }
    val density = LocalDensity.current

    fun targetIndex(): Int {
        val from = apps.indexOfFirst { it.key == dragKey }
        return (from + (dragOffset / slotWidthPx).roundToInt()).coerceIn(0, apps.lastIndex)
    }

    val iconSize = LocalIconSize.current
    // On wide screens the dock stays a compact bar in the middle instead of stretching edge to edge.
    val maxDockWidth = (iconSize + 40.dp) * layout.dockCapacity.coerceAtLeast(apps.size) + 16.dp
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    Box(
        Modifier
            .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
            .widthIn(max = maxDockWidth)
            .fillMaxWidth()
            .onGloballyPositioned { onBounds(it.boundsInRoot()) }
            .clip(RoundedCornerShape(28.dp))
            .background(Color.White.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().onGloballyPositioned { slotWidthPx = it.size.width.toFloat() / apps.size.coerceAtLeast(1) },
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (apps.isEmpty()) {
                Text("Dock: drag apps here from the drawer", color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(20.dp))
            }
            apps.forEach { app ->
                var menu by remember { mutableStateOf(false) }
                AppTile(
                    label = app.label,
                    showLabel = false,
                    onClick = { actions.launch(app) },
                    onLongClick = { menu = true },
                    icon = { AppIconImage(app) },
                    modifier = Modifier.weight(1f).alpha(if (dragKey == app.key) 0.25f else 1f),
                    gestures = Modifier.homeItemGestures(
                        label = app.label,
                        onTap = { actions.launch(app) },
                        onLongPress = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
                        onDragStart = { menu = false; dragKey = app.key; dragOffset = 0f; onDragActive(true) },
                        onDrag = { dragOffset += it.x },
                        onDragEnd = {
                            viewModel.moveInDock(app.key, targetIndex())
                            dragKey = null
                            onDragActive(false)
                        },
                    ),
                    menu = {
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Remove from dock") }, onClick = { menu = false; viewModel.removeFromDock(app.key) })
                            IconMenuItems(app.key, viewModel, actions) { menu = false }
                            DropdownMenuItem(text = { Text("App info") }, onClick = { menu = false; actions.appInfo(listOf(app)) })
                        }
                    },
                )
            }
        }
        dragKey?.let { key ->
            val app = apps.firstOrNull { it.key == key } ?: return@let
            val from = apps.indexOf(app)
            val to = targetIndex()
            val slotDp = with(density) { slotWidthPx.toDp() }
            // Where it will land.
            Box(
                Modifier.offset(x = slotDp * to).width(slotDp).height(iconSize + 16.dp).padding(2.dp)
                    .border(2.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(18.dp)),
            )
            // The icon under the finger.
            Box(
                Modifier
                    .offset { IntOffset((slotWidthPx * from + dragOffset).roundToInt(), 0) }
                    .width(slotDp)
                    .height(iconSize + 16.dp)
                    .graphicsLayer { scaleX = 1.1f; scaleY = 1.1f },
                contentAlignment = Alignment.Center,
            ) { AppIconImage(app) }
        }
    }
    }
}
