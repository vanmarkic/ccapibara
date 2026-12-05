package com.ccapibara.rpsync.ui

import com.ccapibara.rpsync.ui.viewer.stepPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerNavigationTest {
    @Test fun next_and_previous_inside_bounds() {
        assertEquals(3, stepPage(current = 2, count = 5, delta = +1))
        assertEquals(1, stepPage(current = 2, count = 5, delta = -1))
    }

    @Test fun no_previous_on_first_photo() = assertNull(stepPage(current = 0, count = 5, delta = -1))

    @Test fun no_next_on_last_photo() = assertNull(stepPage(current = 4, count = 5, delta = +1))

    @Test fun single_photo_has_no_neighbours() {
        assertNull(stepPage(current = 0, count = 1, delta = +1))
        assertNull(stepPage(current = 0, count = 1, delta = -1))
    }
}
