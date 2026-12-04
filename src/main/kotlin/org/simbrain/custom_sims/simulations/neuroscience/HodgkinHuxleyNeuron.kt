/**
 * A single Hodgkin-Huxley neuron with pulse and steady current injection, channel block sliders, and plots of its
 * voltage and gating variables. A first look at the action potential: threshold, the gates, repetitive firing,
 * the refractory period, and sodium channel block.
 */
package org.simbrain.custom_sims.simulations.neuroscience

import org.simbrain.custom_sims.*
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.Neuron
import org.simbrain.network.updaterules.HodgkinHuxleyData
import org.simbrain.network.updaterules.HodgkinHuxleyRule
import org.simbrain.plot.timeseries.TimeSeriesPlotComponent
import org.simbrain.util.place
import org.simbrain.util.point
import org.simbrain.util.updateAction
import org.simbrain.workspace.Workspace
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

val hodgkinHuxleyNeuron = newSim("hodgkin_huxley_neuron") {
    workspace.clearWorkspace()

    val networkComponent = addNetworkComponent("Hodgkin-Huxley neuron")
    val network = networkComponent.network
    network.timeStep = HH_TIME_STEP

    network.addNetworkModels(
        Neuron(HodgkinHuxleyRule()).apply {
            label = HH_NEURON
            location = point(0, 0)
            activation = HodgkinHuxleyRule.RESTING_POTENTIAL
        },
        usePlacementManager = false
    )

    fun TimeSeriesPlotComponent.configure(lower: Double, upper: Double) = apply {
        model.fixedWidth = true
        model.windowSize = (HH_PLOT_WINDOW_MS / HH_TIME_STEP).roundToInt()
        model.isAutoRange = false
        model.rangeLowerBound = lower
        model.rangeUpperBound = upper
    }
    addTimeSeriesComponent(HH_VOLTAGE_PLOT, "Voltage (mV)").configure(-80.0, 50.0)
    addTimeSeriesComponent(HH_GATES_PLOT, listOf("m (sodium activation)", "h (sodium inactivation)",
        "n (potassium activation)")).configure(0.0, 1.0)

    setUpHodgkinHuxleyNeuron(workspace)

    addSidebarInfo(
        """
        # Hodgkin-Huxley neuron

        This simulation shows how a neuron fires an action potential, or spike: why it takes a big enough
        push, what the membrane's channels do during it, and why a second spike cannot follow right away. The
        model is the one Alan Hodgkin and Andrew Huxley built in 1952 from the squid giant axon, which won them
        the Nobel Prize and is still the basis of most detailed neuron models.

        The membrane has two kinds of voltage-gated channel. Sodium channels open quickly when the voltage rises,
        letting sodium rush in and push the voltage up further. That feedback makes the spike. Sodium channels
        then close (inactivate), and slower potassium channels open, letting potassium out and bringing the
        voltage back down.

        # Simulation Details

        The neuron uses the
        [Hodgkin-Huxley](https://docs.simbrain.net/docs/network/neurons/hodgkinHuxley.html) rule. Time is in
        milliseconds and current in µA/cm².

        Three gates control the channels, each between 0 (closed) and 1 (open). They are shown in the `Gates`
        plot.
        - m: sodium activation, which opens quickly as voltage rises.
        - h: sodium inactivation, which closes slowly as voltage rises. Sodium flows only when m is high and h
          has not yet closed.
        - n: potassium activation, which opens slowly as voltage rises.

        ## Control Panel Settings

        - `Pulse`: Inject a 1 ms pulse of current.
        - `Pulse size`: Current of each pulse.
        - `Second pulse after (ms)`: When above 0, `Pulse` sends a second pulse this long after the first.
        - `Steady current`: Current injected all the time.
        - `Sodium channels (%)`: Percent of sodium channels that work. Lower it to block them.
        - `Potassium channels (%)`: Percent of potassium channels that work.

        # Activities

        ## Activity 1: All or none
        1. Press play. Set `Pulse size` to 5 and press `Pulse`.
            - The voltage bumps up a few millivolts, then falls back. Not enough sodium channels opened to
              start the feedback.
        2. Set `Pulse size` to 10 and press `Pulse`, then try 20.
            - Each time the neuron fires a full spike to about +40 mV. Above threshold (about 7 here), a bigger
              pulse makes the spike come sooner, not bigger.

        ## Activity 2: The gates
        1. Fire a spike and watch the `Gates` plot.
            - m shoots up first: sodium channels open and the voltage rises. Then h falls and n rises, more
              slowly. Sodium shuts off, potassium flows out, and the voltage drops.
            - The voltage briefly dips below rest, to about −75 mV, while n is still high. It recovers as n
              closes again.

        ## Activity 3: Steady current
        1. Set `Steady current` to 10.
            - The neuron fires regularly, about every 15 ms.
        2. Raise it to 20.
            - It fires faster, about every 12 ms.
        3. Lower it to 3.
            - The firing stops. Below about 6, a steady current is not enough to keep the neuron firing.

        ## Activity 4: Refractory period
        1. Set `Steady current` to 0, `Pulse size` to 10, and `Second pulse after (ms)` to 5. Press `Pulse`.
            - Only one spike. The second pulse came while h was still low, so too few sodium channels could
              open. This is the refractory period.
        2. Set `Second pulse after (ms)` to 20 and press `Pulse`.
            - Two spikes. By then h had recovered. Find the shortest delay that gives two spikes.

        ## Activity 5: Block sodium channels
        1. Set `Second pulse after (ms)` to 0. Set `Sodium channels (%)` to 0 and press `Pulse`.
            - No spike, however big the pulse. The pufferfish toxin TTX blocks sodium channels this way, which
              is why it paralyzes.
        2. Set `Sodium channels (%)` to 50.
            - A pulse of 10 now fails, but 20 still works. With fewer channels, it takes more current to reach
              threshold.

        ## Explore further
        - Set `Potassium channels (%)` to 0. Why does the voltage climb and stay up, instead of coming back
          down?

        # References

        Hodgkin, A. L., & Huxley, A. F. (1952).
        [_A quantitative description of membrane current and its application to conduction and excitation in nerve_](https://doi.org/10.1113/jphysiol.1952.sp004764).
        Journal of Physiology, 117(4), 500–544.
        """.trimIndent(),
        width = 340
    )
}.registerReopenFunction { workspace -> setUpHodgkinHuxleyNeuron(workspace) }

private const val HH_NEURON = "Neuron"
private const val HH_TIME_STEP = 0.025
private const val HH_PLOT_WINDOW_MS = 60.0
private const val HH_PULSE_MS = 1.0
private const val HH_VOLTAGE_PLOT = "Voltage"
private const val HH_GATES_PLOT = "Gates"

private suspend fun SimulationScope.setUpHodgkinHuxleyNeuron(workspace: Workspace) {
    val networkComponent = workspace.componentList.filterIsInstance<NetworkComponent>().first()
    val network = networkComponent.network
    val neuron = network.freeNeurons.first { it.label == HH_NEURON }
    // Looked up each time, since committing the neuron's property dialog replaces the rule with a copy
    fun rule() = neuron.updateRule as? HodgkinHuxleyRule
    val plots = workspace.componentList.filterIsInstance<TimeSeriesPlotComponent>()
    val voltagePlot = plots.first { it.name == HH_VOLTAGE_PLOT }
    val gatesPlot = plots.first { it.name == HH_GATES_PLOT }

    var steadyCurrent = rule()?.backgroundCurrent ?: 0.0
    var pulseSize = 10.0
    var secondPulseDelay = 0.0
    // Changed by the controls while the update action reads it, so it must be safe to change during iteration
    val pulseStarts = CopyOnWriteArrayList<Double>()

    fun injectedCurrent(time: Double): Double {
        pulseStarts.removeIf { time >= it + HH_PULSE_MS }
        val pulsing = pulseStarts.any { time >= it }
        return steadyCurrent + if (pulsing) pulseSize else 0.0
    }

    network.updateManager.addAction(updateAction("Inject current and plot") {
        rule()?.backgroundCurrent = injectedCurrent(network.time)
        val data = neuron.dataHolder as HodgkinHuxleyData
        voltagePlot.model.addData(0, network.time, neuron.activation)
        gatesPlot.model.addData(0, network.time, data.m)
        gatesPlot.model.addData(1, network.time, data.h)
        gatesPlot.model.addData(2, network.time, data.n)
    })

    withGui {
        val controlPanel = createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
            addButton("Pulse") {
                pulseStarts += network.time
                if (secondPulseDelay > 0) pulseStarts += network.time + secondPulseDelay
                rule()?.backgroundCurrent = injectedCurrent(network.time)
            }.apply { toolTipText = "Inject a 1 ms pulse of current." }
            addSlider("Pulse size", 0.0, 30.0, pulseSize, 1.0, toolTip = "Current of each pulse, in µA/cm².") {
                pulseSize = it
            }
            addSlider("Second pulse after (ms)", 0.0, 30.0, secondPulseDelay, 1.0,
                toolTip = "When above 0, each press of Pulse sends a second pulse this long after the first.") {
                secondPulseDelay = it
            }
            addSlider("Steady current", 0.0, 30.0, steadyCurrent, 1.0,
                toolTip = "Current injected all the time, in µA/cm².") {
                steadyCurrent = it
                rule()?.backgroundCurrent = injectedCurrent(network.time)
            }
            addSlider("Sodium channels (%)", 0.0, 100.0, rule()?.sodiumChannels ?: 100.0, 10.0,
                toolTip = "Percent of sodium channels that work.") {
                rule()?.sodiumChannels = it
            }
            addSlider("Potassium channels (%)", 0.0, 100.0, rule()?.potassiumChannels ?: 100.0, 10.0,
                toolTip = "Percent of potassium channels that work.") {
                rule()?.potassiumChannels = it
            }
        }.awaitLayout()
        val networkWidth = 260
        place(networkComponent, controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP, networkWidth, 260)
        val plotX = controlPanel.rightEdgeWithGap() + networkWidth + SIM_WINDOW_GAP
        place(voltagePlot, plotX, SIM_WINDOW_GAP, 560, 300)
        place(gatesPlot, plotX, SIM_WINDOW_GAP + 300 + SIM_WINDOW_GAP, 560, 300)
    }
}
