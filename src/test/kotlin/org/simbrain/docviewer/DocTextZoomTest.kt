package org.simbrain.docviewer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DocTextZoomTest {

    @Test
    fun `test that zooming steps through the levels and stops at the ends`() {
        val levels = DocTextZoom.levels
        assertEquals(levels, generateSequence(levels.first()) { DocTextZoom.larger(it) }.take(levels.size).toList())
        assertEquals(levels.last(), DocTextZoom.larger(levels.last()))
        assertEquals(levels.first(), DocTextZoom.smaller(levels.first()))
        assertEquals(DocTextZoom.STANDARD, DocTextZoom.smaller(DocTextZoom.larger(DocTextZoom.STANDARD)))
    }

    @Test
    fun `test that every font size scales with the zoom`() {
        assertTrue("body { font-size: 12pt; }" in DocTextZoom.cssRules(100))
        assertTrue("body { font-size: 24pt; }" in DocTextZoom.cssRules(200))
        assertTrue("h1 { font-size: 36pt; }" in DocTextZoom.cssRules(200))
    }

    @Test
    fun `test that rendered documentation leaves font sizes to the zoom`() {
        assertTrue("font-size" !in DocViewer().renderedText)
    }
}
