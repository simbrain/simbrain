/**
 * Selects one of two output values using a strict input threshold for neurons and layers.
 */
package org.simbrain.network.updaterules

import org.simbrain.network.core.Layer
import org.simbrain.network.core.Network
import org.simbrain.network.core.Neuron
import org.simbrain.network.updaterules.interfaces.BoundedUpdateRule
import org.simbrain.network.util.EmptyMatrixData
import org.simbrain.network.util.EmptyScalarData
import org.simbrain.util.UserParameter
import org.simbrain.util.stats.ProbabilityDistribution
import java.util.*

class ThresholdRule : NeuronUpdateRule<EmptyScalarData, EmptyMatrixData>, BoundedUpdateRule {

    @UserParameter(label = "Threshold", description = "Input must exceed this threshold to produce the upper value.", increment = .1, order = 1)
    var threshold: Double = .5

    override var upperBound: Double = 1.0

    override var lowerBound: Double = 0.0

    constructor()

    constructor(floor: Double, ceil: Double, threshold: Double) {
        this.upperBound = ceil
        this.lowerBound = floor
        this.threshold = threshold
    }

    override fun copy(): ThresholdRule {
        val bn = ThresholdRule()
        bn.threshold = threshold
        bn.setCeiling(upperBound)
        bn.setFloor(lowerBound)
        return bn
    }

    context(network: Network)
    override fun apply(layer: Layer, dataHolder: EmptyMatrixData) {
        for (i in 0 until layer.activations.nrow()) {
            layer.activations[i, 0] = thresholdRule(layer.inputs[i, 0])
        }
    }

    context(network: Network)
    override fun apply(neuron: Neuron, data: EmptyScalarData) {
        neuron.activation = thresholdRule(neuron.input)
    }

    fun thresholdRule(inputVal: Double): Double {
        return if (inputVal > threshold) {
            upperBound
        } else {
            lowerBound
        }
    }

    override fun createMatrixData(size: Int): EmptyMatrixData {
        return EmptyMatrixData
    }

    override fun createScalarData(): EmptyScalarData {
        return EmptyScalarData
    }

    override fun getRandomValue(randomizer: ProbabilityDistribution?): Double {
        val rand = Random()
        return if (rand.nextBoolean()) upperBound else lowerBound
    }

    override val name: String
        get() = "Threshold"

    fun setCeiling(ceiling: Double) {
        this.upperBound = ceiling
    }

    fun setFloor(floor: Double) {
        this.lowerBound = floor
    }

    override fun contextualIncrement(n: Neuron) {
        n.activation = upperBound
    }

    override fun contextualDecrement(n: Neuron) {
        n.activation = lowerBound
    }

    override val graphicalLowerBound: Double
        get() = lowerBound

    override val graphicalUpperBound: Double
        get() = upperBound

    override val timeType: Network.TimeType
        get() = Network.TimeType.DISCRETE

}