package com.kevin.arclauncher

import android.app.Application
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.os.Build
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kevin.arclauncher.data.AppEntry
import com.kevin.arclauncher.data.HomeItem
import com.kevin.arclauncher.data.IconPack
import com.kevin.arclauncher.data.IconLoader
import com.kevin.arclauncher.data.LauncherLayout
import com.kevin.arclauncher.data.LayoutStore
import com.kevin.arclauncher.data.addPage
import com.kevin.arclauncher.data.insertPage
import com.kevin.arclauncher.data.moveInDock
import com.kevin.arclauncher.data.placeApp
import com.kevin.arclauncher.data.addWidget
import com.kevin.arclauncher.data.moveToPage
import com.kevin.arclauncher.data.removePage
import com.kevin.arclauncher.data.removeWidget
import com.kevin.arclauncher.data.resizeWidget
import com.kevin.arclauncher.data.defaultGridFor
import com.kevin.arclauncher.data.withGrid
import com.kevin.arclauncher.data.moveItem
import com.kevin.arclauncher.data.normalized
import com.kevin.arclauncher.ui.WIDGET_ROW_HEIGHT_DP
import com.kevin.arclauncher.widgets.LauncherWidgetHost
import com.kevin.arclauncher.data.addToDock
import com.kevin.arclauncher.data.addToHome
import com.kevin.arclauncher.data.groupIntoFolder
import com.kevin.arclauncher.data.hide
import com.kevin.arclauncher.data.removeFromDock
import com.kevin.arclauncher.data.removeFromFolder
import com.kevin.arclauncher.data.removeFromHome
import com.kevin.arclauncher.data.removePackage
import com.kevin.arclauncher.data.renameFolder
import com.kevin.arclauncher.data.ungroup
import com.kevin.arclauncher.data.unhide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.ceil

class LauncherViewModel(application: Application) : AndroidViewModel(application) {
    private val launcherApps = application.getSystemService(LauncherApps::class.java)
    private val userManager = application.getSystemService(UserManager::class.java)
    private val store = LayoutStore(application)

    val iconLoader = application.resources.displayMetrics.let {
        IconLoader(application, it.densityDpi, (64 * it.density).toInt())
    }

    val widgetHost = LauncherWidgetHost(application)
    private val widgetManager = AppWidgetManager.getInstance(application)

    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps = _apps.asStateFlow()

    private val _layout = MutableStateFlow(store.load().let { saved ->
        // First run on this install (or an upgrade from before grids were adjustable): pick a grid
        // that suits the screen. Phones keep the 4x6 they always had.
        if (saved.gridChosen) saved
        else defaultGridFor(application.resources.configuration.smallestScreenWidthDp)
            .let { (c, r) -> saved.withGrid(c, r).normalized() }
            .also(store::save)
    })
    val layout = _layout.asStateFlow()

    /** Fires when the Home button is pressed while we're already the front activity. */
    private val _homePresses = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val homePresses = _homePresses.asSharedFlow()

    private var reloadJob: Job? = null

    // LauncherApps pushes install / uninstall / update events for every user profile.
    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) {
            iconLoader.evict(packageName)
            val serial = userManager.getSerialNumberForUser(user)
            edit { it.removePackage(packageName, serial) }
            reload()
        }

        override fun onPackageAdded(packageName: String, user: UserHandle) = reload()

        override fun onPackageChanged(packageName: String, user: UserHandle) {
            iconLoader.evict(packageName)
            reload()
        }

        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()

        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload()
    }

    init {
        launcherApps.registerCallback(callback, Handler(Looper.getMainLooper()))
        reload()
        // Keep the icon loader in step with custom icons and the chosen icon pack.
        viewModelScope.launch {
            _layout.collect { iconLoader.configure(it.customIcons, it.iconPack) }
        }
    }

    override fun onCleared() {
        launcherApps.unregisterCallback(callback)
    }

    fun reload() {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { queryApps() }
            _apps.value = list
            if (!_layout.value.initialized && list.isNotEmpty()) seedDefaults(list)
        }
    }

    fun onHomePressed() {
        _homePresses.tryEmit(Unit)
    }

    private fun queryApps(): List<AppEntry> {
        val self = getApplication<Application>().packageName
        return userManager.userProfiles.flatMap { user ->
            val serial = userManager.getSerialNumberForUser(user)
            runCatching { launcherApps.getActivityList(null, user) }.getOrDefault(emptyList())
                .filter { it.componentName.packageName != self }
                .map {
                    AppEntry(
                        key = "${it.componentName.flattenToShortString()}#$serial",
                        label = it.label.toString(),
                        component = it.componentName,
                        user = user,
                        userSerial = serial,
                        info = it,
                    )
                }
        }
    }

    /** First run: dock gets the default phone / messages / browser / camera apps. */
    private fun seedDefaults(list: List<AppEntry>) {
        val pm = getApplication<Application>().packageManager
        val me = Process.myUserHandle()
        fun keyFor(pkg: String?) = list.firstOrNull { it.packageName == pkg && it.user == me }?.key
        fun defaultFor(intent: Intent) = keyFor(
            pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
                ?.takeIf { it != "android" } // "android" means the "choose an app" resolver
        )

        val dock = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://")),
            Intent(MediaStore.ACTION_IMAGE_CAPTURE),
        ).mapNotNull(::defaultFor).distinct()
        val home = listOf(
            "com.android.vending",
            "com.google.android.apps.photos",
            "com.google.android.gm",
            "com.google.android.apps.maps",
            "com.android.settings",
        ).mapNotNull(::keyFor).filterNot { it in dock }

        edit { it.addToDock(dock).addToHome(home, 0).copy(initialized = true) }
    }

    private fun edit(change: (LauncherLayout) -> LauncherLayout) {
        _layout.update { change(it).normalized() }
        store.save(_layout.value)
    }

    fun groupIntoFolder(keys: List<String>, name: String, targetFolderId: String?, page: Int) =
        edit { it.groupIntoFolder(keys, name, targetFolderId, UUID.randomUUID().toString(), page) }

    fun addToHome(keys: List<String>, page: Int) = edit { it.addToHome(keys, page) }

    /** Returns how many of [keys] are now in the dock. */
    fun addToDock(keys: List<String>): Int {
        edit { it.addToDock(keys) }
        return keys.count { it in _layout.value.dock }
    }

    fun moveToDock(item: HomeItem.App): Boolean {
        if (addToDock(listOf(item.key)) == 0) return false
        edit { it.removeFromHome(item) }
        return true
    }

    fun removeFromHome(item: HomeItem) = edit { it.removeFromHome(item) }
    fun removeFromDock(key: String) = edit { it.removeFromDock(key) }
    fun renameFolder(id: String, name: String) = edit { it.renameFolder(id, name) }
    fun removeFromFolder(id: String, key: String) = edit { it.removeFromFolder(id, key) }
    fun ungroup(id: String) = edit { it.ungroup(id) }
    fun hide(keys: Collection<String>) = edit { it.hide(keys) }
    fun unhide(keys: Collection<String>) = edit { it.unhide(keys) }

    fun setSearchBarVisible(visible: Boolean) = edit { it.copy(showSearchBar = visible) }
    fun addPage(after: Int) = edit { it.addPage(after) }
    fun insertPage(index: Int) = edit { it.insertPage(index) }
    fun setHomePage(index: Int) = edit { it.copy(homePage = index) }
    fun setClockVisible(visible: Boolean) = edit { it.copy(showClock = visible) }
    fun moveInDock(key: String, index: Int) = edit { it.moveInDock(key, index) }
    fun placeApp(key: String, page: Int, x: Int, y: Int) = edit { it.placeApp(key, page, x, y) }
    fun setIconPack(packageName: String?) = edit { it.copy(iconPack = packageName) }

    /**
     * Shortcut (five taps on the date): switches to the built-in Bear Bones icons, or back to the apps' own icons.
     * Returns the message to show.
     */
    fun toggleBearIcons(): String {
        val app = getApplication<Application>()
        if (!IconPack.hasBuiltIn(app)) return "The bears are still hibernating."
        val on = _layout.value.iconPack != app.packageName
        setIconPack(if (on) app.packageName else null)
        return if (on) "Bear mode on." else "Bear mode off."
    }

    /** Ask once per launch whether to become the default Home app. */
    var askedToBeDefault = false

    /** Saves a picture as [key]'s icon: decoded at icon size, center-cropped square, stored as PNG. */
    fun setCustomIcon(key: String, uri: Uri) {
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching {
                    val app = getApplication<Application>()
                    val source = ImageDecoder.createSource(app.contentResolver, uri)
                    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        val scale = CUSTOM_ICON_PX.toFloat() / minOf(info.size.width, info.size.height)
                        decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                    val side = minOf(bitmap.width, bitmap.height)
                    val square = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
                    val file = File(iconLoader.iconDir, "${UUID.randomUUID()}.png")
                    file.outputStream().use { square.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    file.name
                }.getOrNull()
            } ?: return@launch
            _layout.value.customIcons[key]?.let { File(iconLoader.iconDir, it).delete() }
            edit { it.copy(customIcons = it.customIcons + (key to name)) }
        }
    }

    fun resetIcon(key: String) {
        _layout.value.customIcons[key]?.let { File(iconLoader.iconDir, it).delete() }
        edit { it.copy(customIcons = it.customIcons - key) }
    }
    fun moveToPage(item: HomeItem, from: Int, to: Int) = edit { it.moveToPage(item, from, to) }

    /** Removes a page and frees the widgets that were on it. */
    fun removePage(index: Int) {
        _layout.value.pages.getOrNull(index)?.items?.filterIsInstance<HomeItem.Widget>()?.forEach { widgetHost.deleteAppWidgetId(it.id) }
        edit { it.removePage(index) }
    }

    /** Widget providers from every user profile, for the widget picker. */
    fun widgetProviders(): List<AppWidgetProviderInfo> =
        userManager.userProfiles.flatMap { runCatching { widgetManager.getInstalledProvidersForProfile(it) }.getOrDefault(emptyList()) }

    fun appWidgetInfo(id: Int): AppWidgetProviderInfo? = widgetManager.getAppWidgetInfo(id)

    /** Places an already bound (and configured) widget, sized from the provider's own cell hints. */
    fun placeWidget(page: Int, id: Int, info: AppWidgetProviderInfo) {
        val (spanX, spanY) = defaultSpan(info)
        edit { it.addWidget(page, HomeItem.Widget(id, spanX, spanY)) }
    }

    fun resizeWidget(id: Int, spanX: Int, spanY: Int) = edit { it.resizeWidget(id, spanX, spanY) }

    fun setGrid(columns: Int, rows: Int) = edit { it.withGrid(columns, rows) }

    fun removeWidget(id: Int) {
        widgetHost.deleteAppWidgetId(id)
        edit { it.removeWidget(id) }
    }

    private fun defaultSpan(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val columns = _layout.value.columns
        val rows = _layout.value.rows
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellWidth > 0 && info.targetCellHeight > 0) {
            return info.targetCellWidth.coerceIn(1, columns) to info.targetCellHeight.coerceIn(1, rows)
        }
        // minWidth/minHeight are pixels; turn them into our grid cells. Cells are measured on the
        // shorter screen side so the answer is the same in either orientation.
        val res = getApplication<Application>().resources
        val density = res.displayMetrics.density
        val cellWidthDp = (res.configuration.smallestScreenWidthDp - 24f) / columns
        val x = ceil(info.minWidth / density / cellWidthDp).toInt().coerceIn(1, columns)
        val y = ceil(info.minHeight / density / WIDGET_ROW_HEIGHT_DP).toInt().coerceIn(1, rows)
        return x to y
    }

    /** Drag-and-drop: returns false if the spot is taken. */
    fun moveItem(page: Int, item: HomeItem, x: Int, y: Int): Boolean {
        val moved = _layout.value.moveItem(page, item, x, y) ?: return false
        edit { moved }
        return true
    }

    /** Dropping one app onto another makes a folder in the target's spot. */
    fun dropOnApp(page: Int, target: HomeItem.App, dragged: HomeItem.App) =
        groupIntoFolder(listOf(target.key, dragged.key), "Folder", null, page)

    fun addToFolder(folderId: String, key: String, page: Int) = groupIntoFolder(listOf(key), "", folderId, page)
}

private const val CUSTOM_ICON_PX = 192

