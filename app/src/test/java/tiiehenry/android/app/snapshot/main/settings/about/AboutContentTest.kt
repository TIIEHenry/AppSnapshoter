package tiiehenry.android.app.snapshot.main.settings.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutContentTest {

    @Test
    fun `sections stay in developer community app info order`() {
        assertEquals(
            listOf("name", "bio", "email", "coolapk", "wechat", "wechat_qr"),
            AboutContent.developer().map { it.id },
        )
        assertEquals(
            listOf("telegram", "qq_channel", "qq_channel_qr"),
            AboutContent.community().map { it.id },
        )
        assertEquals(
            listOf("source", "license", "attributions"),
            AboutContent.appInfo().map { it.id },
        )
    }

    @Test
    fun `blank group number omits the group row and a number puts it first`() {
        assertTrue(AboutContent.community().none { it.action == AboutAction.JoinGroup })
        val withGroup = AboutContent.communityItems("778350277")
        assertEquals("qq_group", withGroup.first().id)
        assertEquals(AboutAction.JoinGroup, withGroup.first().action)
        assertEquals("778350277", withGroup.first().value)
        assertEquals("telegram", withGroup[1].id)
    }

    @Test
    fun `developer and community stay on their own channels`() {
        val developer = AboutContent.developer().map { it.id }
        val community = AboutContent.community().map { it.id }
        assertTrue(developer.none { it == "telegram" || it.startsWith("qq_") })
        assertTrue(community.none { it == "email" || it == "coolapk" || it.startsWith("wechat") })
    }

    @Test
    fun `name is only Clarence Henry`() {
        val items = AboutContent.developer() + AboutContent.community() + AboutContent.appInfo()
        val names = items.filter { it.value == "Clarence Henry" }
        assertEquals(listOf("name"), names.map { it.id })
        assertTrue(items.none { it.value.contains("亨利") })
    }

    @Test
    fun `app info keeps source license and a subpage for notices`() {
        val info = AboutContent.appInfo()
        assertEquals(AboutAction.Url, info[0].action)
        assertEquals("https://github.com/TIIEHenry/AppSnapshoter", info[0].target)
        assertEquals(AboutAction.None, info[1].action)
        assertEquals("GPL-3.0", info[1].value)
        assertEquals(AboutAction.SubPage, info[2].action)
    }

    @Test
    fun `links are https and nothing points at a local path`() {
        val items = AboutContent.developer() + AboutContent.community() + AboutContent.appInfo()
        items.filter { it.action == AboutAction.Url }.forEach { item ->
            assertTrue(item.target, item.target.startsWith("https://"))
        }
        assertTrue(AboutContent.developer().first { it.id == "email" }.target.startsWith("mailto:"))
        items.forEach { item ->
            assertFalse(item.value.startsWith("/"))
            assertFalse(item.value.startsWith("file:"))
            assertFalse(item.target.startsWith("file:"))
            assertFalse(item.target.startsWith("/"))
        }
    }

    @Test
    fun `about page has no update action`() {
        val items = AboutContent.developer() + AboutContent.community() + AboutContent.appInfo()
        assertTrue(items.none { it.id.contains("update") || it.id.contains("changelog") })
    }

    @Test
    fun `attributions are sorted by name and keep the previous components`() {
        val names = AboutContent.attributions.map { it.name }
        assertEquals(names.sortedWith(String.CASE_INSENSITIVE_ORDER), names)
        assertEquals(
            listOf(
                "AndroidX",
                "FastJSON2",
                "Glide",
                "GNU Tar",
                "Kotlin Coroutines",
                "libsu",
                "Material Components",
                "MMKV",
                "Zstandard",
            ),
            names,
        )
        assertEquals("bumptech", AboutContent.attributions.first { it.name == "Glide" }.author)
        assertEquals("GPL-3.0", AboutContent.attributions.first { it.name == "GNU Tar" }.license)
    }

    @Test
    fun `version text matches the identity format`() {
        assertEquals("v1.3.0 (Build 6)", AboutContent.versionText("1.3.0", 6))
    }

    @Test
    fun `join targets try qq schemes before an optional https page`() {
        val targets = AboutContent.joinGroupTargets("778350277")
        assertEquals(2, targets.size)
        assertTrue(targets[0].startsWith("mqqapi://"))
        assertTrue(targets[0].contains("uin=778350277"))
        assertTrue(targets[1].startsWith("mqq://"))
        val withWeb = AboutContent.joinGroupTargets("778350277", "https://qm.qq.com/q/example")
        assertEquals("https://qm.qq.com/q/example", withWeb.last())
        assertThrows(IllegalArgumentException::class.java) {
            AboutContent.joinGroupTargets("")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AboutContent.joinGroupTargets("12a")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AboutContent.joinGroupTargets("778350277", "http://example.com")
        }
    }
}
