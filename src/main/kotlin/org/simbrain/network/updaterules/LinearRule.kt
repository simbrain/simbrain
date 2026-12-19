package org.simbrain.network.updaterules

import org.simbrain.network.core.Layer
import org.simbrain.network.core.Network
import org.simbrain.network.core.Neuron
import org.simbrain.network.updaterules.interfaces.BatchActivation
import org.simbrain.network.updaterules.interfaces.BoundedUpdateRule
import org.simbrain.network.updaterules.interfaces.DifferentiableUpdateRule
import org.simbrain.network.updaterules.interfaces.NoisyUpdateRule
import org.simbrain.network.util.EmptyMatrixData
import org.simbrain.network.util.EmptyScalarData
import org.simbrain.util.UserParameter
import org.simbrain.util.applyFunction
import org.simbrain.util.copyFrom
import org.simbrain.util.math.SimbrainMath
import org.simbrain.util.propertyeditor.GuiEditable
import org.simbrain.util.stats.ProbabilityDistribution
import org.simbrain.util.stats.distributions.UniformRealDistribution
import smile.math.matrix.Matrix
import kotlin.math.max

/**
 * **LinearNeuron** is a standard linear neuron.
 */
open class LinearRule : NeuronUpdateRule<EmptyScalarData, EmptyMatrixData>(), DifferentiableUpdateRule, BatchActivation,
    NoisyUpdateRule, BoundedUpdateRule {
    override var upperBound by GuiEditable(
        initValue = DEFAULT_UPPER_BOUND,
        label = "Upper bound",
        description = "Upper bound that determines the maximum level of activity of a node.",
        order = -20,
        onUpdate = {
            enableWidget(widgetValue(::clippingType) == ClippingType.PiecewiseLinear)
        }
    )

    override var lowerBound by GuiEditable(
        initValue = DEFAULT_LOWER_BOUND,
        label = "Lower bound",
        description = "Lower bound that determines the minimum level of activity of a node.",
        order = -10,
        onUpdate = {
            enableWidget(widgetValue(::clippingType) == ClippingType.PiecewiseLinear)
        }
    )

    @UserParameter(
        label = "Type",
        description = "No clipping, clip floor and ceiling (piecewise linear), clip floor (relu).",
        order = 10
    )
    var clippingType = ClippingType.PiecewiseLinear

    /**
     * Note that Relu case ignores provided bounds, though those bounds are still used by contextual increment and
     * decrement.
     */
    enum class ClippingType {
        NoClipping {
            override fun toString(): String {
                return "No clipping"
            }
        },
        PiecewiseLinear {
            override fun toString(): String {
                return "Piecewise linear"
            }
        },
        Relu {
            override fun toString(): String {
                return "Relu"
            }
        }
    }

    @UserParameter(label = "Slope", description = "Slope of linear rule.", increment = .1, order = 20)
    var slope = 1.0

    override var noiseGenerator: ProbabilityDistribution = UniformRealDistribution()

    /**
     * Add noise to the neuron.
     */
    override var addNoise = false

    context(network: Network)
    override fun apply(neuron: Neuron, data: EmptyScalarData) {
        neuron.activation = linearRule(neuron.input)
    }

    context(network: Network)
    override fun apply(layer: Layer, dataHolder: EmptyMatrixData) {
        layer.activations.copyFrom(layer.inputs.applyFunction(::linearRule))
    }

    // A subclass, such as ProductRule, may compute its layer update differently
    override val activatesBatches get() = javaClass == LinearRule::class.java

    override fun activateColumns(netInputs: Matrix): Matrix = netInputs.applyFunction(::linearRule)

    fun linearRule(input: Double): Double {
        var ret = input * slope
        if (addNoise) {
            ret += noiseGenerator.sampleDouble()
        }
        return when (clippingType) {
            ClippingType.NoClipping -> ret
            ClippingType.Relu -> max(0.0, ret)
            ClippingType.PiecewiseLinear -> SimbrainMath.clip(ret, lowerBound, upperBound)
        }
    }

    override fun createMatrixData(size: Int): EmptyMatrixData {
        return EmptyMatrixData
    }

    override fun createScalarData(): EmptyScalarData {
        return EmptyScalarData
    }

    override val timeType: Network.TimeType
        get() = Network.TimeType.DISCRETE

    override fun copy(): LinearRule {
        val ln = LinearRule()
        ln.slope = slope
        ln.clippingType = clippingType
        ln.addNoise = addNoise
        ln.upperBound = upperBound
        ln.lowerBound = lowerBound
        ln.noiseGenerator = noiseGenerator.copy()
        return ln
    }

    override fun getDerivative(input: Double): Double {
        return when (clippingType) {
            ClippingType.NoClipping -> slope
            ClippingType.Relu -> if (input <= 0) 0.0 else slope
            ClippingType.PiecewiseLinear -> if (input <= lowerBound || input >= upperBound) 0.0 else slope
        }
    }

    override val name: String
        get() = "Linear"

}


/**
 * The Default upper bound.
 */
private const val DEFAULT_UPPER_BOUND = 10.0

/**
 * The Default lower bound.
 */
private const val DEFAULT_LOWER_BOUND = -10.0
