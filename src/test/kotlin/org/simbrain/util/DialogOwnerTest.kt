/** Tests how the shared dialogs choose the window that owns them. */
package org.simbrain.util

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.SwingUtilities

class DialogOwnerTest {

    @Test
    fun `test that a closed dialog gives way to the window that owned it`() = SwingUtilities.invokeAndWait {
        val frame = JFrame().apply { setSize(200, 100); isVisible = true }
        val dialog = JDialog(frame).apply { setSize(100, 50); isVisible = true }
        try {
            assertSame(dialog, dialog.nearestShowing())
            dialog.dispose()
            assertSame(frame, dialog.nearestShowing())
        } finally {
            frame.dispose()
        }
        assertNull(dialog.nearestShowing())
    }
}
