package org.simbrain.network.updaterules

import org.simbrain.network.core.*
import org.simbrain.network.updaterules.interfaces.NoisyUpdateRule
import org.simbrain.network.util.SpikingMatrixData
import org.simbrain.network.util.SpikingScalarData
import org.simbrain.util.UserParameter
import org.simbrain.util.addi
import org.simbrain.util.copyFrom
import org.simbrain.util.stats.ProbabilityDistribution
import org.simbrain.util.stats.distributions.UniformRealDistribution
import smile.math.matrix.Matrix

/**
 * IzhikevichNeuron. Default values correspond to "tonic spiking".
 *
 * https://docs.simbrain.net/docs/network/neurons/izhikevich.html
 *
 * Implementation is based on  Izhikevich (2004), “Which Model to Use For Cortical Spiking Neurons,” IEEE Transactions on Neural Networks
 *
 */
class IzhikevichRule : SpikingNeuronUpdateRule<IzhikevichScalarData, IzhikevichMatrixData>(), NoisyUpdateRule {

    @UserParameter(
        label = "A",
        description = "Parameter for recovery variable.",
        increment = .01,
        order = 1,
        probDist = "Uniform",
        probParam1 = .01,
        probParam2 = .12
    )
    var a: Double = 0.02

    @UserParameter(
        label = "B",
        description = "Parameter for recovery variable.",
        increment = .01,
        order = 2,
        probDist = "Uniform",
        probParam1 = .15,
        probParam2 = .3
    )
    var b: Double = 0.2

    @UserParameter(
        label = "C",
        description = "The value for v which occurs after a spike.",
        increment = .01,
        order = 3,
        probDist = "Uniform",
        probParam1 = -70.0,
        probParam2 = -45.0
    )
    var c: Double = -65.0

    @UserParameter(
        label = "D",
        description = "A constant value added to u after spikes.",
        increment = .01,
        order = 4,
        probDist = "Uniform",
        probParam1 = 0.02,
        probParam2 = 10.0
    )
    var d: Double = 6.0

    /**
     * Constant background current.
     */
    @UserParameter(label = "I bkgd", description = "Constant background current.", increment = .1, order = 5)
    var backgroundCurrent = 14.0

    @UserParameter(label = "Threshold", description = "Threshold value to signal a spike. (Note that all of Izhikevich's results assume a threshold of 30, so change at your own risk).", increment = .1, order = 10)
    var threshold = 30.0

    override var noiseGenerator: ProbabilityDistribution = UniformRealDistribution()

    override var addNoise = false

    override fun copy(): IzhikevichRule {
        val ir = IzhikevichRule()
        ir.a = a
        ir.b = b
        ir.c = c
        ir.d = d
        ir.setiBg(getiBg())
        ir.addNoise = addNoise
        ir.threshold = threshold
        ir.noiseGenerator = noiseGenerator.copy()
        return ir
    }

    override fun createScalarData(): IzhikevichScalarData {
        return IzhikevichScalarData()
    }

    override fun createMatrixData(size: Int): IzhikevichMatrixData {
        return IzhikevichMatrixData(size)
    }

    context(network: Network)
    override fun apply(neuron: Neuron, data: IzhikevichScalarData) {
        val activation = neuron.activation
        var inputs = neuron.input
        if (addNoise) {
            inputs += noiseGenerator.sampleDouble()
        }
        inputs += backgroundCurrent
        val (newActivation, spiked, newRecovery) = izhikevichRule(network.timeStep, inputs, activation, data.recovery)
        neuron.activation = newActivation
        neuron.isSpike = spiked
        data.recovery = newRecovery
    }

    context(network: Network)
    override fun apply(layer: Layer, dataHolder: IzhikevichMatrixData) {
        if (layer is NeuronArray) {
            val inputs = layer.inputs

            if (addNoise) {
                inputs.addi(noiseGenerator.sampleDouble(layer.size))
            }

            inputs.add(backgroundCurrent)

            // Written straight into arrays: this runs every step for every neuron in the array
            val oldActivations = layer.activations
            val recoveryMatrix = dataHolder.recoveryMatrix
            val activations = DoubleArray(layer.size)
            val spikes = BooleanArray(layer.size)
            for (i in 0 until layer.size) {
                val state = izhikevichRule(network.timeStep, inputs[i, 0], oldActivations[i, 0], recoveryMatrix[i, 0])
                activations[i] = state.activation
                spikes[i] = state.isSpiked
                recoveryMatrix[i, 0] = state.recovery
            }

            layer.activations = Matrix.column(activations)
            dataHolder.setHasSpiked(spikes)
        }
    }

    private fun izhikevichRule(
        timeStep: Double,
        input: Double,
        activation: Double,
        recovery: Double
    ): IzhikevichState {
        var newRecovery = recovery + timeStep * (a * (b * activation - recovery))
        var value = activation + timeStep * (.04 * (activation * activation) + 5 * activation + 140 - recovery + input)
        if (value >= threshold) {
            value = c
            newRecovery += d
            return IzhikevichState(value, true, newRecovery)
        }
        return IzhikevichState(value, false, newRecovery)
    }

    /** A voltage anywhere between the reset value and the spike peak. */
    override fun getRandomValue(randomizer: ProbabilityDistribution?): Double = (threshold - c) * Math.random() + c

    fun getiBg(): Double {
        return backgroundCurrent
    }

    fun setiBg(iBg: Double) {
        this.backgroundCurrent = iBg
    }

    override val activationIsVoltage get() = true

    override val name: String
        get() = "Izhikevich"

    override val graphicalUpperBound: Double
        get() = threshold

    override val graphicalLowerBound: Double
        get() = c

}

data class IzhikevichState(val activation: Double, val isSpiked: Boolean, val recovery: Double)

class IzhikevichScalarData(
    @UserParameter(label = "Recovery", increment = .01, order = 1)
    var recovery: Double = 0.0
) : SpikingScalarData() {
    override fun copy(): SpikingScalarData {
        val copy = IzhikevichScalarData()
        copy.recovery = recovery
        return copy
    }
}

class IzhikevichMatrixData(size: Int) : SpikingMatrixData(size) {
    @UserParameter(label = "Recovery matrix", description = "Recovery matrix for each neuron")
    var recoveryMatrix = Matrix(size, 1)
    override fun copy(): SpikingMatrixData {
        return IzhikevichMatrixData(size).also {
            commonCopy(it)
            it.recoveryMatrix.copyFrom(recoveryMatrix)
        }
    }
}
