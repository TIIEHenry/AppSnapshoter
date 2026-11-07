package tiiehenry.android.app.snapshot.main.selectapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.IFileSystem
import java.lang.reflect.Proxy

class SelectAppSelectionTest {

    private val fs = stub<IFileSystem>()
    private val appManager = stub<IAppManager>()
    private val a = AppInfo(fs, appManager, "com.a")
    private val b = AppInfo(fs, appManager, "com.b")

    @Test fun `first long press enters multi select with the pressed app checked`() {
        val selection = SelectAppSelection()
        assertTrue(selection.enterMultiSelectWith(a))
        assertTrue(selection.isMultiSelectMode)
        assertEquals(listOf(a), selection.getSelectedApps())
    }

    @Test fun `long press while already multi selecting keeps the selection`() {
        val selection = SelectAppSelection()
        selection.enterMultiSelectWith(a)
        selection.toggle(b, true)

        assertFalse(selection.enterMultiSelectWith(a))
        assertTrue(selection.isMultiSelectMode)
        assertEquals(listOf(a, b), selection.getSelectedApps())
    }

    private inline fun <reified T> stub(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, _, _ ->
            throw UnsupportedOperationException()
        } as T
}
