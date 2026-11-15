package tiiehenry.android.app.snapshot.main.apps
// 验收：AS-10.3。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsCatalogUiTest {

    @Test
    fun `unloaded catalog shows loading even when flags are false`() {
        assertTrue(
            AppsCatalogUi.shouldShowLoading(
                catalogLoaded = false,
                isAppsLoading = false,
                isLocalProcessing = false,
            )
        )
    }

    @Test
    fun `loaded idle catalog does not show loading`() {
        assertFalse(
            AppsCatalogUi.shouldShowLoading(
                catalogLoaded = true,
                isAppsLoading = false,
                isLocalProcessing = false,
            )
        )
    }

    @Test
    fun `catalog fetch or local bind keeps loading`() {
        assertTrue(
            AppsCatalogUi.shouldShowLoading(
                catalogLoaded = true,
                isAppsLoading = true,
                isLocalProcessing = false,
            )
        )
        assertTrue(
            AppsCatalogUi.shouldShowLoading(
                catalogLoaded = true,
                isAppsLoading = false,
                isLocalProcessing = true,
            )
        )
    }

    @Test
    fun `empty map without users is not a catalog`() {
        assertFalse(AppsCatalogUi.shouldBindCatalog(emptyMap<Int, List<String>>()))
        assertTrue(AppsCatalogUi.shouldBindCatalog(mapOf(0 to emptyList<String>())))
    }

    @Test
    fun `catalog is loaded only after users were fetched`() {
        assertFalse(AppsCatalogUi.isSuccessfulCatalog(userCount = 0, loadSucceeded = true))
        assertFalse(AppsCatalogUi.isSuccessfulCatalog(userCount = 1, loadSucceeded = false))
        assertTrue(AppsCatalogUi.isSuccessfulCatalog(userCount = 1, loadSucceeded = true))
    }

    @Test
    fun `visible retry requests only when unloaded and not in flight`() {
        assertTrue(
            AppsCatalogUi.shouldRequestCatalog(
                catalogLoaded = false,
                isAppsLoading = false,
                attemptsUsed = 0,
            )
        )
        assertFalse(
            AppsCatalogUi.shouldRequestCatalog(
                catalogLoaded = false,
                isAppsLoading = true,
                attemptsUsed = 0,
            )
        )
        assertFalse(
            AppsCatalogUi.shouldRequestCatalog(
                catalogLoaded = true,
                isAppsLoading = false,
                attemptsUsed = 0,
            )
        )
        assertFalse(
            AppsCatalogUi.shouldRequestCatalog(
                catalogLoaded = false,
                isAppsLoading = false,
                attemptsUsed = AppsCatalogUi.MAX_VISIBLE_ATTEMPTS,
            )
        )
    }

    @Test
    fun `retry delay increases with completed attempts`() {
        assertTrue(AppsCatalogUi.retryDelayMs(0) < AppsCatalogUi.retryDelayMs(1))
        assertTrue(AppsCatalogUi.retryDelayMs(1) < AppsCatalogUi.retryDelayMs(3))
    }

    @Test
    fun `unloaded idle catalog requests until the attempt cap then stops`() {
        var attempts = 0
        repeat(AppsCatalogUi.MAX_VISIBLE_ATTEMPTS) {
            val (step, next) = AppsCatalogUi.nextCatalogEnsure(
                catalogLoaded = false,
                isAppsLoading = false,
                attemptsUsed = attempts,
            )
            assertEquals(AppsCatalogUi.CatalogEnsureStep.REQUEST, step)
            assertEquals(attempts + 1, next)
            attempts = next
        }
        val (step, next) = AppsCatalogUi.nextCatalogEnsure(
            catalogLoaded = false,
            isAppsLoading = false,
            attemptsUsed = attempts,
        )
        assertEquals(AppsCatalogUi.CatalogEnsureStep.STOP, step)
        assertEquals(AppsCatalogUi.MAX_VISIBLE_ATTEMPTS, next)
    }

    @Test
    fun `in flight catalog waits and does not consume an attempt`() {
        val atStart = AppsCatalogUi.nextCatalogEnsure(
            catalogLoaded = false,
            isAppsLoading = true,
            attemptsUsed = 0,
        )
        assertEquals(AppsCatalogUi.CatalogEnsureStep.WAIT, atStart.first)
        assertEquals(0, atStart.second)
        val atCap = AppsCatalogUi.nextCatalogEnsure(
            catalogLoaded = false,
            isAppsLoading = true,
            attemptsUsed = AppsCatalogUi.MAX_VISIBLE_ATTEMPTS,
        )
        assertEquals(AppsCatalogUi.CatalogEnsureStep.WAIT, atCap.first)
        assertEquals(AppsCatalogUi.MAX_VISIBLE_ATTEMPTS, atCap.second)
    }

    @Test
    fun `loaded catalog stops without consuming an attempt`() {
        val idle = AppsCatalogUi.nextCatalogEnsure(
            catalogLoaded = true,
            isAppsLoading = false,
            attemptsUsed = 2,
        )
        assertEquals(AppsCatalogUi.CatalogEnsureStep.STOP, idle.first)
        assertEquals(2, idle.second)
        val loading = AppsCatalogUi.nextCatalogEnsure(
            catalogLoaded = true,
            isAppsLoading = true,
            attemptsUsed = 2,
        )
        assertEquals(AppsCatalogUi.CatalogEnsureStep.STOP, loading.first)
        assertEquals(2, loading.second)
    }

    @Test
    fun `cleared attempts request again`() {
        val stopped = AppsCatalogUi.nextCatalogEnsure(
            catalogLoaded = false,
            isAppsLoading = false,
            attemptsUsed = AppsCatalogUi.MAX_VISIBLE_ATTEMPTS,
        )
        assertEquals(AppsCatalogUi.CatalogEnsureStep.STOP, stopped.first)
        val restarted = AppsCatalogUi.nextCatalogEnsure(
            catalogLoaded = false,
            isAppsLoading = false,
            attemptsUsed = 0,
        )
        assertEquals(AppsCatalogUi.CatalogEnsureStep.REQUEST, restarted.first)
        assertEquals(1, restarted.second)
    }
}
