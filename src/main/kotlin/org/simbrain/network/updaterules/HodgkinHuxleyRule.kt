/**
 * The Hodgkin-Huxley model of the squid giant axon, the classic conductance-based account of the action potential.
 * Voltage uses today's convention (mV, inside relative to outside, resting near −65) and is the neuron's
 * activation. The three gating variables live in [HodgkinHuxleyData], one set per neuron.
 *
 * Based on Hodgkin, A. L., & Huxley, A. F. (1952). A quantitative description of membrane current and its
 * application to conduction and excitation in nerve. Journal of Physiology, 117(4), 500–544, with the voltage
 * shifted to a resting potential of −65 mV as in Dayan & Abbott (2001), Theoretical Neuroscience, ch. 5.
 */
package org.simbrain.network.updaterules

import org.simbrain.network.core.Network
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.SpikingNeuronUpdateRule
import org.simbrain.network.updaterules.interfaces.NoisyUpdateRule
import org.simbrain.network.util.SpikingMatrixData
import org.simbrain.network.util.SpikingScalarData
import org.simbrain.util.UserParameter
import org.simbrain.util.math.SimbrainMath.clip
import org.simbrain.util.stats.ProbabilityDistribution
import org.simbrain.util.stats.distributions.UniformRealDistribution
import kotlin.math.abs
import kotlin.math.exp

/**
 * Hodgkin-Huxley neuron. Input and background current are injected current in µA/cm². Time is in ms.
 *
 * Integrated by exponential Euler, as in Brian and NEURON, rather than the forward Euler most rules use: over one
 * step the conductances are held fixed, so the voltage and each gate relax exponentially toward a target value, which
 * is solved exactly. Forward Euler overshoots at the spike's large conductances and diverges at time steps above about
 * 0.05 ms; this stays stable at any step, and accuracy needs a step of about 0.01 to 0.025 ms.
 */
class HodgkinHuxleyRule : SpikingNeuronUpdateRule<HodgkinHuxleyData, SpikingMatrixData>(), NoisyUpdateRule {

    @UserParameter(
        label = "Sodium channels (%)",
        description = "Percent of sodium channels available. 0 blocks them all, as the toxin TTX does.",
        minimumValue = 0.0,
        increment = 10.0,
        order = 1
    )
    var sodiumChannels = 100.0

    @UserParameter(
        label = "Potassium channels (%)",
        description = "Percent of potassium channels available. 0 blocks them all, as TEA does.",
        minimumValue = 0.0,
        increment = 10.0,
        order = 2
    )
    var potassiumChannels = 100.0

    @UserParameter(
        label = "Sodium reversal potential (mV)",
        description = "Voltage at which no net sodium current flows.",
        increment = 1.0,
        order = 3
    )
    var sodiumReversal = 50.0

    @UserParameter(
        label = "Potassium reversal potential (mV)",
        description = "Voltage at which no net potassium current flows.",
        increment = 1.0,
        order = 4
    )
    var potassiumReversal = -77.0

    @UserParameter(
        label = "Capacitance (µF/cm²)",
        description = "Membrane capacitance. Higher capacitance makes the voltage change more slowly.",
        minimumValue = 0.01,
        increment = 0.1,
        order = 5
    )
    var capacitance = 1.0

    @UserParameter(
        label = "Background current (µA/cm²)",
        description = "Constant current injected into the neuron, added to its input.",
        increment = 0.5,
        order = 6
    )
    var backgroundCurrent = 0.0

    override var noiseGenerator: ProbabilityDistribution = UniformRealDistribution()

    override var addNoise: Boolean = false

    override fun createScalarData() = HodgkinHuxleyData()

    context(network: Network)
    override fun apply(neuron: Neuron, data: HodgkinHuxleyData) {
        val v = neuron.activation
        var current = neuron.input + backgroundCurrent
        if (addNoise) {
            current += noiseGenerator.sampleDouble()
        }
        val rates = GatingRates(v)
        val sodiumConductance = MAX_SODIUM_CONDUCTANCE * sodiumChannels / 100 * data.m * data.m * data.m * data.h
        val potassiumConductance = MAX_POTASSIUM_CONDUCTANCE * potassiumChannels / 100 * data.n * data.n * data.n * data.n
        val sodium = sodiumConductance * (v - sodiumReversal)
        val potassium = potassiumConductance * (v - potassiumReversal)

        // With conductances fixed over the step, the voltage relaxes toward the level where the currents balance
        val totalConductance = sodiumConductance + potassiumConductance + LEAK_CONDUCTANCE
        val targetV = (sodiumConductance * sodiumReversal + potassiumConductance * potassiumReversal +
            LEAK_CONDUCTANCE * LEAK_REVERSAL + current) / totalConductance
        // Clipped, as in FitzhughNagumo, so a huge input cannot push the gating rates' exponentials to infinity
        val newV = clip(targetV + (v - targetV) * exp(-network.timeStep * totalConductance / capacitance), -1000.0, 1000.0)
        data.m = relax(data.m, rates.am, rates.bm)
        data.h = relax(data.h, rates.ah, rates.bh)
        data.n = relax(data.n, rates.an, rates.bn)
        data.sodiumCurrent = sodium
        data.potassiumCurrent = potassium

        neuron.activation = newV
        neuron.isSpike = v < SPIKE_THRESHOLD && newV >= SPIKE_THRESHOLD
    }

    /** A gate with opening rate [open] and closing rate [close], relaxed over one time step toward its steady state. */
    context(network: Network)
    private fun relax(gate: Double, open: Double, close: Double): Double {
        val steadyState = open / (open + close)
        return steadyState + (gate - steadyState) * exp(-network.timeStep * (open + close))
    }

    /** A voltage from −80 to −55 mV, straddling the firing threshold, so a randomized cell may or may not fire. */
    override fun getRandomValue(randomizer: ProbabilityDistribution?): Double = -80.0 + 25.0 * Math.random()

    override fun copy() = HodgkinHuxleyRule().also {
        it.sodiumChannels = sodiumChannels
        it.potassiumChannels = potassiumChannels
        it.sodiumReversal = sodiumReversal
        it.potassiumReversal = potassiumReversal
        it.capacitance = capacitance
        it.backgroundCurrent = backgroundCurrent
        it.addNoise = addNoise
        it.noiseGenerator = noiseGenerator.copy()
    }

    override val activationIsVoltage get() = true

    override val name: String
        get() = "Hodgkin-Huxley"

    override val graphicalLowerBound: Double
        get() = -80.0

    override val graphicalUpperBound: Double
        get() = 40.0

    companion object {
        const val RESTING_POTENTIAL = -65.0
        private const val MAX_SODIUM_CONDUCTANCE = 120.0
        private const val MAX_POTASSIUM_CONDUCTANCE = 36.0
        private const val LEAK_CONDUCTANCE = 0.3

        /** Chosen so that the membrane rests at exactly [RESTING_POTENTIAL]. */
        private const val LEAK_REVERSAL = -54.387

        /** A spike is counted when the voltage rises through this level. */
        private const val SPIKE_THRESHOLD = 0.0
    }
}

/** Hodgkin and Huxley's voltage-dependent opening (a) and closing (b) rates, per ms, at membrane voltage [v]. */
private class GatingRates(v: Double) {
    val am = 0.1 * linoid(v + 40, 10.0)
    val bm = 4 * exp(-(v + 65) / 18)
    val ah = 0.07 * exp(-(v + 65) / 20)
    val bh = 1 / (1 + exp(-(v + 35) / 10))
    val an = 0.01 * linoid(v + 55, 10.0)
    val bn = 0.125 * exp(-(v + 65) / 80)

    fun steadyState(open: Double, close: Double) = open / (open + close)
}

/** x / (1 − e^(−x/k)), with its limit k at x = 0. */
private fun linoid(x: Double, k: Double) = if (abs(x) < 1e-7) k else x / (1 - exp(-x / k))

/**
 * One neuron's [HodgkinHuxleyRule] state: the gating variables, which start at their resting values, and the
 * latest sodium and potassium currents, for display.
 */
class HodgkinHuxleyData(
    @UserParameter(label = "m", description = "Sodium activation gate", order = 1)
    var m: Double = restingRates.run { steadyState(am, bm) },
    @UserParameter(label = "h", description = "Sodium inactivation gate", order = 2)
    var h: Double = restingRates.run { steadyState(ah, bh) },
    @UserParameter(label = "n", description = "Potassium activation gate", order = 3)
    var n: Double = restingRates.run { steadyState(an, bn) },
) : SpikingScalarData() {

    @UserParameter(label = "Sodium current (µA/cm²)", displayOnly = true, order = 4)
    var sodiumCurrent = 0.0

    @UserParameter(label = "Potassium current (µA/cm²)", displayOnly = true, order = 5)
    var potassiumCurrent = 0.0

    /** Returns the gates to their resting values. */
    override fun clear() {
        m = restingRates.run { steadyState(am, bm) }
        h = restingRates.run { steadyState(ah, bh) }
        n = restingRates.run { steadyState(an, bn) }
    }

    override fun copy() = HodgkinHuxleyData(m, h, n).also {
        it.sodiumCurrent = sodiumCurrent
        it.potassiumCurrent = potassiumCurrent
    }

    private companion object {
        val restingRates = GatingRates(HodgkinHuxleyRule.RESTING_POTENTIAL)
    }
}
