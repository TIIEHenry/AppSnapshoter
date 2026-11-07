package tiiehenry.android.app.snapshot.main.launch.popup

import org.junit.Assert.assertEquals
import org.junit.Test

/** 验收：AS-35.1。 */
class PopupPlacementTest {

    @Test fun `drops down when it fits below`() {
        assertEquals(
            PopupPlacement(above = false, listHeight = null, height = 400),
            placePopup(contentHeight = 400, listHeight = 250, spaceAbove = 1500, spaceBelow = 400, minListHeight = 100),
        )
    }

    @Test fun `flips above when below is short and above fits`() {
        assertEquals(
            PopupPlacement(above = true, listHeight = null, height = 600),
            placePopup(contentHeight = 600, listHeight = 450, spaceAbove = 1600, spaceBelow = 200, minListHeight = 100),
        )
    }

    @Test fun `shrinks the list on the roomier side when neither side fits`() {
        assertEquals(
            PopupPlacement(above = true, listHeight = 850, height = 1000),
            placePopup(contentHeight = 2150, listHeight = 2000, spaceAbove = 1000, spaceBelow = 900, minListHeight = 100),
        )
        assertEquals(
            PopupPlacement(above = false, listHeight = 750, height = 900),
            placePopup(contentHeight = 2150, listHeight = 2000, spaceAbove = 300, spaceBelow = 900, minListHeight = 100),
        )
    }

    @Test fun `list keeps a minimum height and never grows past its content`() {
        assertEquals(
            PopupPlacement(above = true, listHeight = 100, height = 250),
            placePopup(contentHeight = 1150, listHeight = 1000, spaceAbove = 180, spaceBelow = 120, minListHeight = 100),
        )
        assertEquals(
            PopupPlacement(above = true, listHeight = 40, height = 190),
            placePopup(contentHeight = 190, listHeight = 40, spaceAbove = 185, spaceBelow = 120, minListHeight = 100),
        )
    }
}
