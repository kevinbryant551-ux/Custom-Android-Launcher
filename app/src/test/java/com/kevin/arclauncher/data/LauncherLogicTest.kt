package com.kevin.arclauncher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class LauncherLogicTest {
    @Test
    fun sectionKeys() {
        assertEquals("E", sectionKeyFor("Évernote"))
        assertEquals("#", sectionKeyFor("7-Zip"))
        assertEquals("#", sectionKeyFor("Телеграм"))
        assertEquals("M", sectionKeyFor("  maps"))
        assertEquals("#", sectionKeyFor(""))
    }

    @Test
    fun sectionsAreHashFirstThenAlphabeticalCaseInsensitive() {
        val sections = buildSections(listOf("chrome", "Camera", "1Password", "Ádobe", "apple"), { it }, Locale.US)
        assertEquals(listOf("#", "A", "C"), sections.map { it.key })
        assertEquals(listOf("Ádobe", "apple"), sections[1].items)
        assertEquals(listOf("Camera", "chrome"), sections[2].items)
    }

    @Test
    fun searchMatchesSubstringAndInitials() {
        assertTrue(matchesQuery("Google Maps", "map"))
        assertTrue(matchesQuery("Google Maps", "gm"))
        assertFalse(matchesQuery("Google Maps", "xyz"))
    }

    @Test
    fun groupingTakesFirstAppsSlotAndPullsFromOtherFolders() {
        val start = LauncherLayout(
            pages = listOf(
                HomePage(listOf(HomeItem.FolderRef("old"))),
                HomePage(listOf(HomeItem.App("x"), HomeItem.App("a"), HomeItem.App("b"))),
            ),
            folders = mapOf("old" to Folder("old", "Old", listOf("c"))),
        )
        val out = start.groupIntoFolder(listOf("a", "c"), "Games", null, "new", currentPage = 0)
        assertEquals(emptyList<HomeItem>(), out.pages[0].items)
        assertEquals(listOf(HomeItem.App("x"), HomeItem.FolderRef("new"), HomeItem.App("b")), out.pages[1].items)
        assertEquals(listOf("a", "c"), out.folders["new"]!!.apps)
        assertFalse("old" in out.folders) // emptied folder is removed
    }

    @Test
    fun addingToExistingFolderAppends() {
        val start = LauncherLayout(pages = listOf(HomePage(listOf(HomeItem.FolderRef("f")))), folders = mapOf("f" to Folder("f", "Work", listOf("a"))))
        val out = start.groupIntoFolder(listOf("b"), "ignored", "f", "new")
        assertEquals(listOf("a", "b"), out.folders["f"]!!.apps)
        assertEquals(listOf<HomeItem>(HomeItem.FolderRef("f")), out.allItems)
    }

    @Test
    fun ungroupPutsAppsWhereFolderWas() {
        val start = LauncherLayout(
            pages = listOf(HomePage(listOf(HomeItem.App("x"), HomeItem.FolderRef("f"), HomeItem.App("y")))),
            folders = mapOf("f" to Folder("f", "F", listOf("a", "b"))),
        )
        assertEquals(listOf("x", "a", "b", "y"), start.ungroup("f").allItems.map { (it as HomeItem.App).key })
    }

    @Test
    fun dockIsCapped() {
        val out = LauncherLayout().addToDock((1..8).map { "app$it" })
        assertEquals(MIN_DOCK_CAPACITY, out.dock.size)
    }

    @Test
    fun uninstallRemovesEveryReference() {
        val key = "com.foo/.Main#0"
        val start = LauncherLayout(
            pages = listOf(HomePage(listOf(HomeItem.App(key), HomeItem.FolderRef("f")))),
            dock = listOf(key),
            folders = mapOf("f" to Folder("f", "F", listOf(key))),
            hidden = setOf(key),
        )
        val out = start.removePackage("com.foo", 0)
        assertEquals(LauncherLayout(), out)
    }

    @Test
    fun oldSinglePageLayoutMigratesToFirstPage() {
        val old = LauncherLayout(legacyHome = listOf(HomeItem.App("a")))
        val out = old.migrated()
        assertEquals(listOf(HomePage(listOf(HomeItem.App("a")))), out.pages)
        assertTrue(out.legacyHome.isEmpty())
    }

    @Test
    fun pagesCanBeAddedEmptyAndLastPageIsKept() {
        val two = LauncherLayout().addPage(0)
        assertEquals(2, two.pages.size)
        assertEquals(1, two.removePage(1).pages.size)
        assertEquals(1, LauncherLayout().removePage(0).pages.size)
    }

    @Test
    fun widgetsAddResizeMoveAndRemove() {
        val w = HomeItem.Widget(7, 4, 2)
        var l = LauncherLayout().addPage(0).addWidget(1, w)
        assertEquals(listOf<HomeItem>(w), l.pages[1].items)
        l = l.resizeWidget(7, 9, 9)
        val resized = l.pages[1].items.single() as HomeItem.Widget
        assertEquals(4, resized.spanX)
        assertEquals(DEFAULT_ROWS, resized.spanY)
        l = l.moveToPage(resized, 1, 0)
        assertEquals(listOf<HomeItem>(resized), l.pages[0].items)
        assertTrue(l.removeWidget(7).allItems.isEmpty())
    }

    @Test
    fun savedCellsAreKeptAndOthersFillFirstFreeSpot() {
        val a = HomeItem.App("a")
        val b = HomeItem.App("b")
        val w = HomeItem.Widget(1, 2, 2)
        val (placed, overflow) = placeItems(listOf(a, b, w), mapOf(a.cellKey to Cell(3, 4), w.cellKey to Cell(0, 0)), 4, 5)
        assertTrue(overflow.isEmpty())
        assertEquals(Placed(a, 3, 4, 1, 1), placed[0])
        assertEquals(Placed(b, 2, 0, 1, 1), placed[1]) // first free cell after the 2x2 widget
        assertEquals(Placed(w, 0, 0, 2, 2), placed[2])
    }

    @Test
    fun overflowSpillsOntoANewPage() {
        val apps = (1..(DEFAULT_ROWS - 1) * DEFAULT_COLUMNS + 3).map { HomeItem.App("app$it") }
        val out = LauncherLayout(pages = listOf(HomePage(apps))).normalized()
        assertEquals(2, out.pages.size)
        assertEquals((DEFAULT_ROWS - 1) * DEFAULT_COLUMNS, out.pages[0].items.size)
        assertEquals(3, out.pages[1].items.size)
        assertEquals(Cell(0, 0), out.pages[1].cells[apps.last().let { apps[apps.size - 3] }.cellKey])
    }

    @Test
    fun moveItemOnlyIntoFreeCells() {
        val a = HomeItem.App("a")
        val b = HomeItem.App("b")
        val l = LauncherLayout(pages = listOf(HomePage(listOf(a, b)))).normalized()
        assertEquals(null, l.moveItem(0, a, 1, 0)) // b is there
        val moved = l.moveItem(0, a, 2, 3)!!.normalized()
        assertEquals(Cell(2, 3), moved.pages[0].cells[a.cellKey])
        assertEquals(Cell(1, 0), moved.pages[0].cells[b.cellKey]) // b stays put
    }

    @Test
    fun droppingAppOnAppMakesFolderInTargetCell() {
        val a = HomeItem.App("a")
        val b = HomeItem.App("b")
        val l = LauncherLayout(pages = listOf(HomePage(listOf(a, b), mapOf(a.cellKey to Cell(0, 0), b.cellKey to Cell(3, 2)))))
        val out = l.groupIntoFolder(listOf("b", "a"), "Folder", null, "f").normalized()
        assertEquals(listOf<HomeItem>(HomeItem.FolderRef("f")), out.pages[0].items)
        assertEquals(Cell(3, 2), out.pages[0].cells["folder:f"])
        assertEquals(listOf("b", "a"), out.folders["f"]!!.apps)
    }

    @Test
    fun pagesLeftOfHomeKeepHomeAndRemovalAdjustsIt() {
        var l = LauncherLayout()
        l = l.insertPage(0) // new page to the left of home
        assertEquals(2, l.pages.size)
        assertEquals(1, l.homePage)
        l = l.addPage(1) // to the right of home
        assertEquals(1, l.homePage)
        l = l.removePage(0)
        assertEquals(0, l.homePage)
        assertEquals(DEFAULT_ROWS - 1, l.rowsFor(0))
        assertEquals(DEFAULT_ROWS, l.copy(showClock = false).rowsFor(0))
    }

    @Test
    fun dockReorders() {
        val l = LauncherLayout(dock = listOf("a", "b", "c", "d"))
        assertEquals(listOf("b", "c", "a", "d"), l.moveInDock("a", 2).dock)
        assertEquals(listOf("d", "a", "b", "c"), l.moveInDock("d", 0).dock)
    }

    @Test
    fun appFromDrawerLandsInChosenCellAndMovesIfAlreadyOnHome() {
        val a = HomeItem.App("a")
        var l = LauncherLayout(pages = listOf(HomePage(listOf(a)), HomePage())).normalized()
        l = l.placeApp("b", 0, 3, 4).normalized()
        assertEquals(Cell(3, 4), l.pages[0].cells["app:b"])
        l = l.placeApp("a", 1, 2, 2).normalized()
        assertFalse(a in l.pages[0].items)
        assertEquals(Cell(2, 2), l.pages[1].cells[a.cellKey])
    }

    @Test
    fun iconPackComponentsParse() {
        assertEquals("com.foo/com.foo.Main", IconPack.parseComponent("ComponentInfo{com.foo/com.foo.Main}"))
        assertEquals("com.foo/com.foo.Main", IconPack.parseComponent("ComponentInfo{com.foo/.Main}"))
        assertEquals(null, IconPack.parseComponent(":LAUNCHER_ACTION_APP_DRAWER"))
        assertEquals("com.foo/*", IconPack.parseComponent("ComponentInfo{com.foo/*}"))
    }

    @Test
    fun iconPackPrefersExactActivityOverWholePackage() {
        val map = mapOf("com.foo/com.foo.Main" to "bb_phone", "com.foo/*" to "bb_chat", "com.bar/*" to "bb_mail")
        assertEquals("bb_phone", IconPack.drawableFor(map, "com.foo", "com.foo.Main"))
        assertEquals("bb_chat", IconPack.drawableFor(map, "com.foo", "com.foo.Other"))
        assertEquals("bb_mail", IconPack.drawableFor(map, "com.bar", "com.bar.Anything"))
        assertEquals(null, IconPack.drawableFor(map, "com.baz", "com.baz.Main"))
    }

    @Test
    fun gridDefaultsBySmallestWidth() {
        assertEquals(4 to 6, defaultGridFor(411))
        assertEquals(5 to 5, defaultGridFor(673))
        assertEquals(6 to 5, defaultGridFor(800))
    }

    @Test
    fun widerGridKeepsCellsAndAllowsWiderDock() {
        val a = HomeItem.App("a")
        var l = LauncherLayout(pages = listOf(HomePage(listOf(a)))).normalized()
        l = l.moveItem(0, a, 3, 2)!!.withGrid(6, 5).normalized()
        assertEquals(Cell(3, 2), l.pages[0].cells[a.cellKey])
        assertEquals(6, l.dockCapacity)
        assertEquals(6, l.addToDock((1..9).map { "d$it" }).dock.size)
        // a 6-wide widget fits the wider grid
        assertTrue(l.addWidget(0, HomeItem.Widget(1, 6, 1)).normalized().moveItem(0, HomeItem.Widget(1, 6, 1), 0, 3) != null)
    }

    @Test
    fun smallerGridReflowsWithoutLosingItems() {
        val apps = (1..20).map { HomeItem.App("a$it") }
        val l = LauncherLayout(pages = listOf(HomePage(apps))).normalized().withGrid(3, 3).normalized()
        assertEquals(apps.toSet(), l.allItems.toSet())
        assertTrue(l.pages.all { p -> p.cells.values.all { it.x < 3 && it.y < 3 } })
    }

    @Test
    fun shrinkingTheDockNeverDropsApps() {
        val l = LauncherLayout().withGrid(8, 5).addToDock((1..8).map { "d$it" }).withGrid(4, 6)
        assertEquals(8, l.dock.size)
        assertEquals(8, l.addToDock(listOf("new")).dock.size)
    }

    @Test
    fun gridIsClamped() {
        val l = LauncherLayout().withGrid(1, 99)
        assertEquals(GRID_COLUMNS_RANGE.first, l.columns)
        assertEquals(GRID_ROWS_RANGE.last, l.rows)
        assertTrue(l.gridChosen)
    }
}
