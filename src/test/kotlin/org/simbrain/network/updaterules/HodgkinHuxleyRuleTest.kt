package org.simbrain.network.updaterules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.core.Network
import org.simbrain.network.core.Neuron

class HodgkinHuxleyRuleTest {

    private class Cell(timeStep: Double = 0.01, configure: HodgkinHuxleyRule.() -> Unit = {}) {
        val rule = HodgkinHuxleyRule().apply(configure)
        val neuron = Neuron(rule).apply { activation = HodgkinHuxleyRule.RESTING_POTENTIAL }
        val net = Network().apply {
            this.timeStep = timeStep
            addNetworkModelAsync(neuron)
        }
        var spikes = 0
        var peak = Double.NEGATIVE_INFINITY

        /** Runs for [ms] milliseconds with [current] injected, counting spikes and tracking peak voltage. */
        fun run(ms: Double, current: Double = 0.0) {
            rule.backgroundCurrent = current
            repeat((ms / net.timeStep).toInt()) {
                net.update()
                if (with(net) { neuron.isSpike }) spikes++
                peak = maxOf(peak, neuron.activation)
            }
        }
    }

    @Test
    fun `with no input the neuron stays at rest`() {
        val cell = Cell()
        cell.run(50.0)
        assertEquals(HodgkinHuxleyRule.RESTING_POTENTIAL, cell.neuron.activation, 0.01)
        assertEquals(0, cell.spikes)
    }

    @Test
    fun `a brief pulse below threshold fails and one above it fires a full spike`() {
        val weak = Cell().apply { run(1.0, 5.0); run(30.0) }
        assertEquals(0, weak.spikes)
        assertTrue(weak.peak < -40, "a subthreshold pulse should stay well below 0 mV, peaked at ${weak.peak}")

        val strong = Cell().apply { run(1.0, 10.0); run(30.0) }
        assertEquals(1, strong.spikes)
        assertTrue(strong.peak > 30, "an action potential should overshoot 0 mV, peaked at ${strong.peak}")
    }

    @Test
    fun `a steady current makes the neuron fire repeatedly`() {
        val cell = Cell()
        cell.run(100.0, 10.0)
        assertTrue(cell.spikes in 5..9, "expected regular firing, got ${cell.spikes} spikes in 100 ms")
    }

    @Test
    fun `a second pulse fails during the refractory period and works after it`() {
        val early = Cell().apply { run(1.0, 20.0); run(4.0); run(1.0, 20.0); run(30.0) }
        assertEquals(1, early.spikes)

        val late = Cell().apply { run(1.0, 20.0); run(14.0); run(1.0, 20.0); run(30.0) }
        assertEquals(2, late.spikes)
    }

    @Test
    fun `blocking sodium channels prevents spikes`() {
        val cell = Cell(configure = { sodiumChannels = 0.0 })
        cell.run(1.0, 20.0)
        cell.run(30.0)
        assertEquals(0, cell.spikes)
    }

    @Test
    fun `at the default network time step a spike stays finite and the cell returns to rest`() {
        val cell = Cell(timeStep = 0.1)
        cell.run(1.0, 20.0)
        cell.run(50.0)
        assertEquals(1, cell.spikes)
        assertTrue(cell.peak in 30.0..50.0, "peak was ${cell.peak}")
        assertEquals(HodgkinHuxleyRule.RESTING_POTENTIAL, cell.neuron.activation, 0.5)
    }

    @Test
    fun `clearing returns the gates to rest`() {
        val data = HodgkinHuxleyData(m = 0.9, h = 0.1, n = 0.8)
        data.clear()
        val rest = HodgkinHuxleyData()
        assertEquals(listOf(rest.m, rest.h, rest.n), listOf(data.m, data.h, data.n))
    }

    @Test
    fun `copy keeps every parameter`() {
        val rule = HodgkinHuxleyRule().apply {
            sodiumChannels = 50.0
            potassiumChannels = 70.0
            sodiumReversal = 55.0
            potassiumReversal = -80.0
            capacitance = 2.0
            backgroundCurrent = 3.0
        }
        val copy = rule.copy()
        assertEquals(
            listOf(50.0, 70.0, 55.0, -80.0, 2.0, 3.0),
            with(copy) {
                listOf(sodiumChannels, potassiumChannels, sodiumReversal, potassiumReversal, capacitance,
                    backgroundCurrent)
            }
        )
    }
}
