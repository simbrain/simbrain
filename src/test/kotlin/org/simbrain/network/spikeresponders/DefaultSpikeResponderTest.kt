package org.simbrain.network.spikeresponders

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.Synapse
import org.simbrain.network.core.WeightMatrix
import org.simbrain.network.updaterules.HodgkinHuxleyRule
import org.simbrain.network.updaterules.IntegrateAndFireRule
import org.simbrain.network.updaterules.LinearRule
import org.simbrain.network.updaterules.SpikingThresholdRule

class DefaultSpikeResponderTest {

    @Test
    fun `a synapse from a voltage neuron starts with jump and decay, others with no responder`() {
        assertTrue(Synapse(Neuron(HodgkinHuxleyRule()), Neuron()).spikeResponder is JumpAndDecay)
        assertTrue(Synapse(Neuron(LinearRule()), Neuron()).spikeResponder is NonResponder)
        assertTrue(Synapse(Neuron(SpikingThresholdRule()), Neuron()).spikeResponder is NonResponder)
    }

    @Test
    fun `a copied synapse keeps its template's responder`() {
        val template = Synapse(Neuron(IntegrateAndFireRule()), Neuron()).apply { spikeResponder = NonResponder() }
        val copy = Synapse(Neuron(IntegrateAndFireRule()), Neuron(), template)
        assertTrue(copy.spikeResponder is NonResponder)
    }

    @Test
    fun `weight matrices follow the same defaults`() {
        val source = NeuronArray(2).apply { updateRule = IntegrateAndFireRule() }
        assertTrue(WeightMatrix(source, NeuronArray(2)).spikeResponder is JumpAndDecay)
        assertTrue(WeightMatrix(NeuronArray(2), NeuronArray(2)).spikeResponder is NonResponder)
    }
}
