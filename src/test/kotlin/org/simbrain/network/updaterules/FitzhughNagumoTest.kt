package org.simbrain.network.updaterules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.simbrain.network.core.Network
import org.simbrain.network.core.Neuron
import org.simbrain.util.Utils.round

class FitzhughNagumoTest {

    val net = Network()
    val fhRule = FitzhughNagumo()
    val n = Neuron(fhRule)
    init {
        net.addNetworkModelAsync(n)
    }

    @Test
    fun `todo`() {
        repeat(10) {
            net.update()
            println("act=${round(n.activation, 3)}, w=${round((n.dataHolder as FitzHughData).w, 3)}")
        }
    }

    @Test
    fun `a kick from rest records exactly one spike`() {
        val neuron = Neuron(FitzhughNagumo()).apply { activation = 0.5 }
        val network = Network().apply {
            timeStep = 0.1
            addNetworkModelAsync(neuron)
        }
        (neuron.dataHolder as FitzHughData).w = -0.624
        var spikes = 0
        repeat(1000) {
            network.update()
            if (with(network) { neuron.isSpike }) spikes++
        }
        assertEquals(1, spikes)
    }

}
