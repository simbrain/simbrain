package org.simbrain.network.layouts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.core.Neuron
import org.simbrain.util.getSimbrainXStream
import org.simbrain.util.point

class LayoutTest {

    private fun roundTrip(layout: Layout): Layout {
        val xstream = getSimbrainXStream()
        return xstream.fromXML(xstream.toXML(layout)) as Layout
    }

    @Test
    fun `settings survive saving and loading`() {
        val grid = roundTrip(GridLayout(10.0, 20.0, 5)) as GridLayout
        assertEquals(listOf(10.0, 20.0), listOf(grid.hSpacing, grid.vSpacing))
        assertEquals(5, grid.numColumns)
        assertFalse(grid.autoColumns)

        val line = roundTrip(LineLayout(30.0, LineLayout.LineOrientation.VERTICAL)) as LineLayout
        assertEquals(30.0, line.spacing)
        assertEquals(LineLayout.LineOrientation.VERTICAL, line.orientation)
    }

    @Test
    fun `layouts saved field by field can be loaded`() {
        val xstream = getSimbrainXStream()
        val grid = xstream.fromXML(
            """
            <org.simbrain.network.layouts.GridLayout>
              <initialX>1.0</initialX>
              <initialY>2.0</initialY>
              <hSpacing>10.0</hSpacing>
              <vSpacing>20.0</vSpacing>
              <autoColumns>false</autoColumns>
              <numColumns>5</numColumns>
            </org.simbrain.network.layouts.GridLayout>
            """.trimIndent()
        ) as GridLayout
        assertEquals(listOf(10.0, 20.0), listOf(grid.hSpacing, grid.vSpacing))
        assertEquals(5, grid.numColumns)
        assertFalse(grid.autoColumns)
        val neuron = Neuron()
        grid.layoutNeurons(listOf(neuron))
        assertEquals(point(1.0, 2.0), neuron.location)

        val line = xstream.fromXML(
            """
            <org.simbrain.network.layouts.LineLayout>
              <orientation>VERTICAL</orientation>
              <spacing>30.0</spacing>
              <initialX>0.0</initialX>
              <initialY>0.0</initialY>
            </org.simbrain.network.layouts.LineLayout>
            """.trimIndent()
        ) as LineLayout
        assertEquals(30.0, line.spacing)
        assertEquals(LineLayout.LineOrientation.VERTICAL, line.orientation)
    }

    @Test
    fun `a hexagonal grid uses the number of columns it is made with`() {
        val neurons = List(10) { Neuron() }
        HexagonalGridLayout(10.0, 20.0, 5).layoutNeurons(neurons)
        assertEquals(listOf(0.0, 20.0), neurons.map { it.y }.distinct())
    }

    @Test
    fun `a copy has the same settings`() {
        val fixed = HexagonalGridLayout(10.0, 20.0, 5).copy()
        assertEquals(5, fixed.numColumns)
        assertFalse(fixed.autoColumns)
        assertTrue(GridLayout(10.0, 20.0).copy().autoColumns)
    }
}
