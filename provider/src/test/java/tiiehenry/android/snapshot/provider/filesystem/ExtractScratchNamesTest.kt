package tiiehenry.android.snapshot.provider.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import tiiehenry.android.snapshot.provider.service.handler.RootExtractTargets
import java.util.UUID

/** 验收：AS-38.1、AS-38.3。只有恢复数据目录时留下的 `.{包名}.extract-{uuid}` 才算残留。 */
class ExtractScratchNamesTest {
    private val uuid = "0f8fad5b-d9cb-469f-a165-70867728950e"

    @Test fun `the temp directory of a data directory extraction is a leftover of that package`() {
        val token = UUID.randomUUID().toString()
        val scratch = extractScratch("/data/user/0/com.example.app", token)
        assertEquals("/data/user/0/.com.example.app.extract-$token", scratch.temp)
        assertEquals("com.example.app", ExtractScratchNames.leftoverOwner(scratch.temp.substringAfterLast('/')))
        assertEquals("com.extract", ExtractScratchNames.leftoverOwner(".com.extract.extract-$uuid"))
        assertEquals("a_b.c1", ExtractScratchNames.leftoverOwner(".a_b.c1.extract-$uuid"))
    }

    @Test fun `other names are not leftovers`() {
        listOf(
            ".com.example.app.backup-$uuid",
            "com.example.app.extract-$uuid",
            ".com.example.app.extract-$uuid.x",
            ".com.example.app.extract-${uuid.uppercase()}",
            ".com.example.app.extract-1",
            ".com.example.app.extract-",
            ".app.extract-$uuid",
            ".com..app.extract-$uuid",
            ".com.1app.extract-$uuid",
            ". com.app.extract-$uuid",
            ".snapshot-restore-$uuid",
            ".snapshot-$uuid.pending",
            "com.example.app",
            ".stfolder",
            "",
        ).forEach { assertNull(it, ExtractScratchNames.leftoverOwner(it)) }
    }

    @Test fun `the root side deletes only leftover names inside the extraction domain`() {
        val links = mapOf("/data/media/0/Android/data/link" to "/data/system")
        val targets = RootExtractTargets { path ->
            links.entries.fold(path) { p, (link, to) -> if (p == link || p.startsWith("$link/")) to + p.removePrefix(link) else p }
        }
        targets.requireLeftoverScratch("/data/user/0/.com.example.app.extract-$uuid")
        targets.requireLeftoverScratch("/data/user_de/10/.com.example.app.extract-$uuid")
        targets.requireLeftoverScratch("/data/media/0/Android/obb/.com.example.app.extract-$uuid")
        listOf(
            "/data/user/0/.com.example.app.backup-$uuid",
            "/data/user/0/com.example.app",
            "/data/system/.com.example.app.extract-$uuid",
            "/data/local/tmp/.com.example.app.extract-$uuid",
            "/data/media/0/Android/data/link/.com.example.app.extract-$uuid",
            "/data/user/0/../.com.example.app.extract-$uuid",
        ).forEach { path ->
            assertThrows(path, IllegalArgumentException::class.java) { targets.requireLeftoverScratch(path) }
        }
    }
}
