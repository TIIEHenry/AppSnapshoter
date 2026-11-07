package tiiehenry.android.app.snapshot.main.settings

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** 验收：AS-23.1。 */
class IgnoreAppsConfigKeySetTest {

    @get:Rule val temp = TemporaryFolder()
    private lateinit var file: File

    @Before fun setUp() {
        file = File(temp.root, "ignored_apps.json")
        IgnoreAppsConfig.ignoredAppsFileOverride = file
        IgnoreAppsConfig.ignoredAppsTextReader = null
        IgnoreAppsConfig.clearCache()
    }

    @After fun tearDown() {
        IgnoreAppsConfig.ignoredAppsFileOverride = null
        IgnoreAppsConfig.ignoredAppsTextReader = null
        IgnoreAppsConfig.clearCache()
    }

    @Test fun `missing file is an empty set`() {
        assertEquals(emptySet<String>(), IgnoreAppsConfig.ignoredKeySetOrNull())
    }

    @Test fun `legacy package-only keys normalize to user 0`() {
        file.writeText("""["com.a","com.b@10"]""")
        assertEquals(setOf("com.a@0", "com.b@10"), IgnoreAppsConfig.ignoredKeySetOrNull())
    }

    @Test fun `unreadable file is null rather than empty`() {
        file.writeText("[]")
        IgnoreAppsConfig.ignoredAppsTextReader = { throw IOException("boom") }
        assertNull(IgnoreAppsConfig.ignoredKeySetOrNull())
    }

    @Test fun `snapshot changes after the list is edited`() {
        file.writeText("""["com.a@0"]""")
        val before = IgnoreAppsConfig.ignoredKeySetOrNull()
        IgnoreAppsConfig.removeIgnoredApp("com.a", 0)
        val after = IgnoreAppsConfig.ignoredKeySetOrNull()
        assertEquals(setOf("com.a@0"), before)
        assertEquals(emptySet<String>(), after)
    }
}
