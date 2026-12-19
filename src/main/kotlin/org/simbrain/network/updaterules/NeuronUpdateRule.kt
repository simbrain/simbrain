package org.simbrain.network.updaterules

import org.simbrain.network.core.Layer
import org.simbrain.network.core.Network
import org.simbrain.network.core.Neuron
import org.simbrain.network.gui.dialogs.NetworkPreferences.activationRandomizer
import org.simbrain.network.updaterules.activity_generators.LogisticRule
import org.simbrain.network.updaterules.activity_generators.RandomNeuronRule
import org.simbrain.network.updaterules.activity_generators.SinusoidalRule
import org.simbrain.network.updaterules.activity_generators.StochasticRule
import org.simbrain.network.updaterules.interfaces.BoundedUpdateRule
import org.simbrain.network.util.EmptyMatrixData
import org.simbrain.network.util.EmptyScalarData
import org.simbrain.network.util.MatrixDataHolder
import org.simbrain.network.util.ScalarDataHolder
import org.simbrain.util.propertyeditor.CopyableObject
import org.simbrain.util.stats.ProbabilityDistribution
import smile.math.matrix.Matrix
import java.util.*
import java.util.function.Supplier

/**
 * A rule for updating a neuron.
 *
 * @author jyoshimi
 */
abstract class NeuronUpdateRule<out DS : ScalarDataHolder, out DM : MatrixDataHolder> : CopyableObject {
    /**
     * Provides the network level time step.
     */
    protected var timeStepSupplier: Supplier<Double>? = null

    /**
     * Defines the update rule as it applies to scalar data.
     *
     * TODO: Finish doing this for all update rules.
     *
     * @param neuron a reference to a neuron with its parameters and access to parent network (and thus time step, etc).
     * @param data a scalar data holder that can hold data that must be updated with this rule.
     */
    context(network: Network)
    abstract fun apply(neuron: Neuron, data: @UnsafeVariance DS)

    /**
     * The input [neuron] receives from its incoming synapses, given [psrSum], the sum of their post-synaptic
     * responses. Called while the network gathers inputs, before any neuron updates, so source neurons still hold
     * their previous activations whatever order neurons update in. A rule that combines its inputs other than by
     * summing responses (from active sources only, as a product, as phase differences) overrides this, rather than
     * reading source neurons in [apply], where sources updated earlier in the same update already hold new values.
     * The result reaches [apply] as part of [Neuron.input]; per-neuron facts [apply] needs besides go in [data].
     */
    context(network: Network)
    open fun synapticInput(neuron: Neuron, data: @UnsafeVariance DS, psrSum: Double): Double = psrSum

    /**
     * Override to return an appropriate data holder for a given rule.
     */
    open fun createScalarData(): DS {
        return DEFAULT_SCALAR_DATA as DS
    }

    /**
     * Override to define a neural update rule for Neuron Arrays
     *
     * NOTE: Only a few of these have been done.
     *
     * @param layer reference to a layer and its matrix-valued data (inputs, activations).
     * @param dataHolder a holder for mutable data used in matrix versions of an update rule
     */
    context(network: Network)
    open fun apply(layer: Layer, dataHolder: @UnsafeVariance DM) {}

    /**
     * Override to return an appropriate data holder for a given rule.
     */
    open fun createMatrixData(size: Int): DM {
        return DEFAULT_MATRIX_DATA as DM
    }

    /**
     * Returns a name for this update rule.  Used in combo boxes in the GUI.
     *
     * @return the description.
     */
    abstract override val name: String

    /**
     * Returns the type of time update (discrete or continuous) associated with this neuron.
     *
     * @return the time type
     */
    abstract val timeType: Network.TimeType

    /**
     * Returns a deep copy of the update rule.
     *
     * @return Duplicated update rule
     */
    abstract override fun copy(): NeuronUpdateRule<*, *>

    /**
     * Increment a neuron by increment.
     *
     * @param n neuron
     */
    fun incrementActivation(n: Neuron) {
        n.activation = n.activation + n.increment
    }

    /**
     * Decrement a neuron by increment.
     *
     * @param n neuron
     */
    fun decrementActivation(n: Neuron) {
        n.activation = n.activation - n.increment
    }

    /**
     * Increment a neuron by increment, respecting neuron specific constraints. Intended to be overriden.
     *
     * @param n neuron to be incremented
     */
    open fun contextualIncrement(n: Neuron) {
        incrementActivation(n)
        n.clip()
    }

    /**
     * Decrement a neuron by increment, respecting neuron specific constraints. Intended to be overriden.
     *
     * @param n neuron
     */
    open fun contextualDecrement(n: Neuron) {
        decrementActivation(n)
        n.clip()
    }

    open fun getRandomValue(randomizer: ProbabilityDistribution? = null): Double = (randomizer ?: activationRandomizer).sampleDouble()

    open val graphicalLowerBound: Double
        /**
         * Returns a value for lower bound to be used in computing the saturation of neuron nodes. Override this to produce
         * nicer graphics, and fine tune based on display of neurons in common use cases for a given neuron type.
         *
         * @return the graphical lower bound
         */
        get() = if (this is BoundedUpdateRule) {
            (this as BoundedUpdateRule).lowerBound
        } else {
            (-1).toDouble()
        }
    open val graphicalUpperBound: Double
        /**
         * Returns a value for upper bound to be used in computing the saturation of neuron nodes. Override this to produce
         * nicer graphics, and fine tune based on display of neurons in common use cases for a given neuron type.
         *
         * @return the graphical upper bound
         */
        get() = if (this is BoundedUpdateRule) {
            (this as BoundedUpdateRule).upperBound
        } else {
            1.0
        }

    open val graphicalBounds get() = graphicalLowerBound..graphicalUpperBound

    /**
     * Set activation to 0; override for other "clearing" behavior (e.g. setting other variables to 0. Called in Gui
     * when "clear" button pressed.
     *
     * @param neuron reference to parent neuron
     */
    open fun clear(neuron: Neuron) {}

    /**
     * Returns string for tool tip or short description. Override to provide custom information.
     *
     * @param neuron reference to parent neuron
     * @return tool tip text
     */
    open fun getToolTipText(neuron: Neuron): String {
        return neuron.toString()
    }

    open val isSpikingRule: Boolean
        get() = false

    /**
     * Whether activation is a membrane voltage, as in integrate-and-fire or Hodgkin-Huxley. A synapse from such a
     * neuron needs a spike responder, since passing the voltage itself on as input swamps the target, so new
     * synapses get one (see [defaultSpikeResponder]). Rules whose activation is a 0/1 spike or a rate leave this
     * false, even if they spike.
     */
    open val activationIsVoltage: Boolean
        get() = false

    open fun getGraphicalValue(n: Neuron): Double {
        return n.activation
    }

    fun getNeuronArrayTypeMap() = neuronArrayUpdateRules

    override fun getTypeList(): List<Class<out CopyableObject>> = scalarUpdateRules

    companion object {

        /**
         * The maximum number of digits to display in the tool tip.
         */
        private const val MAX_DIGITS = 9

        /**
         * Default data holder for scalar data.
         */
        private val DEFAULT_SCALAR_DATA: ScalarDataHolder = EmptyScalarData

        /**
         * Default data holder for matrix data.
         */
        private val DEFAULT_MATRIX_DATA: MatrixDataHolder = EmptyMatrixData

        /**
         * Rules in this list use a custom zero point.
         * Currently this is set to be between upper and lower bounds.  In the future more
         * options could be added and this could become an enum.
         *
         * Add an update type to this list if a neuron should use a custom zero point
         */
        private val usesCustomZeroPoint = HashSet<Class<*>>(
            Arrays.asList(
                IntegrateAndFireRule::class.java, AdExIFRule::class.java, IzhikevichRule::class.java
            )
        )

        /**
         * Checks if the provided rule uses a custom zero point or not.
         */
        fun usesCustomZeroPoint(rule: NeuronUpdateRule<*, *>): Boolean {
            return usesCustomZeroPoint.contains(rule.javaClass)
        }
    }

    /**
     * Apply provided function to the input to the synapse (that is, the activation of the source neuron, before it is
     * multiplied by the synaptic weight, etc.).
     */
    open fun synapticInputModifier(input: Double): Double {
        return input
    }

    open fun synapticInputModifier(input: Matrix): Matrix {
        return input
    }
}

val scalarUpdateRules = listOf(
    AdditiveRule::class.java,
    AdExIFRule::class.java,
    AfdThermoreceptorRule::class.java,
    AllostaticUpdateRule::class.java,
    ContinuousSigmoidalRule::class.java,
    DecayRule::class.java,
    FitzhughNagumo::class.java,
    GELU::class.java,
    HodgkinHuxleyRule::class.java,
    IACRule::class.java,
    IntegrateAndFireRule::class.java,
    IzhikevichRule::class.java,
    KuramotoRule::class.java,
    LinearRule::class.java,
    LogisticRule::class.java,
    MorrisLecarRule::class.java,
    NakaRushtonRule::class.java,
    PointNeuronRule::class.java,
    ProductRule::class.java,
    RandomNeuronRule::class.java,
    SigmoidalRule::class.java,
    SinusoidalRule::class.java,
    SpikingThresholdRule::class.java,
    StochasticRule::class.java,
    ThreeValueRule::class.java,
    ThresholdRule::class.java
)

val neuronArrayUpdateRules = listOf(
    AdExIFRule::class.java,
    DecayRule::class.java,
    FitzhughNagumo::class.java,
    GELU::class.java,
    IntegrateAndFireRule::class.java,
    IzhikevichRule::class.java,
    LeabraRule::class.java,
    LinearRule::class.java,
    NakaRushtonRule::class.java,
    SigmoidalRule::class.java,
    SoftmaxRule::class.java,
    ThresholdRule::class.java,
    WinnerTakeAllRule::class.java,
)
