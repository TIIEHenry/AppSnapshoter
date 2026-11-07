package tiiehenry.android.snapshot.provider.filesystem

import org.junit.Assert.assertEquals
import org.junit.Test
import tiiehenry.android.snapshot.fs.CompressorAlgorithms.ALGORITHM_TAR
import tiiehenry.android.snapshot.fs.CompressorAlgorithms.ALGORITHM_ZSTD

class FileCompressorAlgorithmTest {

    @Test fun `every produced extension detects back to its algorithm`() {
        for (algorithm in listOf(ALGORITHM_ZSTD, ALGORITHM_TAR)) {
            val file = "/sdcard/snap/pkg/data" + archiveExtension(algorithm)
            assertEquals(algorithm, detectArchiveAlgorithm(file))
        }
    }

    @Test fun `extensions match the archive formats`() {
        assertEquals(".tar.zst", archiveExtension(ALGORITHM_ZSTD))
        assertEquals(".tar", archiveExtension(ALGORITHM_TAR))
    }

    @Test fun `suffixes map to algorithms`() {
        assertEquals(ALGORITHM_ZSTD, detectArchiveAlgorithm("user.tar.zst"))
        assertEquals(ALGORITHM_ZSTD, detectArchiveAlgorithm("user.zst"))
        assertEquals(ALGORITHM_TAR, detectArchiveAlgorithm("user.tar"))
        assertEquals(ALGORITHM_TAR, detectArchiveAlgorithm("apks.apk"))
    }

    @Test fun `an unknown suffix falls back to zstd`() {
        assertEquals(ALGORITHM_ZSTD, detectArchiveAlgorithm("user.bin"))
        assertEquals(ALGORITHM_ZSTD, detectArchiveAlgorithm("user"))
    }

    @Test fun `a known algorithm is used as given`() {
        assertEquals(ALGORITHM_ZSTD, decompressAlgorithm(ALGORITHM_ZSTD, "user.tar"))
        assertEquals(ALGORITHM_TAR, decompressAlgorithm(ALGORITHM_TAR, "user.tar.zst"))
    }

    @Test fun `an empty, missing or unknown algorithm is detected from the file`() {
        assertEquals(ALGORITHM_TAR, decompressAlgorithm("", "data.tar"))
        assertEquals(ALGORITHM_TAR, decompressAlgorithm(null, "data.tar"))
        assertEquals(ALGORITHM_ZSTD, decompressAlgorithm("lz4", "data.tar.zst"))
    }
}
