package org.simbrain.network.gui.dialogs

import org.simbrain.network.connections.AllToAll
import org.simbrain.network.gui.WandPalette
import org.simbrain.util.*
import org.simbrain.util.stats.distributions.NormalDistribution
import org.simbrain.util.stats.distributions.UniformRealDistribution
import java.awt.Color

/**
 * Controls how receptive field trace boxes behave on hover.
 */
enum class ReceptiveFieldTraceMode {
    /** Automatically navigate to the traced channel/filter and show boxes. */
    AUTO_NAVIGATE,
    /** Show trace boxes only when the user is already viewing the matching channel. */
    HIGHLIGHT_MATCHED,
    /** Always show trace boxes regardless of the currently viewed channel. */
    HIGHLIGHT_ALL
}

object NetworkPreferences: PreferenceHolder() {

    @UserParameter(
        label = "Network background color",
        description = "Background color of the network canvas",
        tab = "Colors",
        order = 10
    )
    var backgroundColorTheme by ThemeColorPreference(NetworkTheme.pair { it.canvasBackground })
    val backgroundColor: Color get() = backgroundColorTheme.resolved

    @UserParameter(
        label = "Node hot color",
        description = "Color for neurons with high positive activation or excitatory polarity",
        tab = "Colors",
        order = 20
    )
    var hotNodeColorTheme by ThemeColorPreference(NetworkTheme.pair { it.hotNode })
    val hotNodeColor: Color get() = hotNodeColorTheme.resolved

    @UserParameter(
        label = "Node cool color",
        description = "Color for neurons with low/negative activation or inhibitory polarity",
        tab = "Colors",
        order = 30
    )
    var coolNodeColorTheme by ThemeColorPreference(NetworkTheme.pair { it.coolNode })
    val coolNodeColor: Color get() = coolNodeColorTheme.resolved

    @UserParameter(
        label = "Connection line color",
        description = "Color for connections between neurons",
        tab = "Colors",
        order = 40
    )
    var connectionLineColorTheme by ThemeColorPreference(NetworkTheme.pair { it.connectionLine })
    val connectionLineColor: Color get() = connectionLineColorTheme.resolved

    @UserParameter(
        label = "Gap junction color",
        description = "Color of gap junction lines and channel glyphs",
        tab = "Colors",
        order = 45
    )
    var gapJunctionColorTheme by ThemeColorPreference(NetworkTheme.pair { it.gapJunction })
    val gapJunctionColor: Color get() = gapJunctionColorTheme.resolved

    @UserParameter(
        label = "Coupling color",
        description = "Color of the arrows of couplings between objects in a network",
        tab = "Colors",
        order = 46
    )
    var couplingColorTheme by ThemeColorPreference(NetworkTheme.pair { it.coupling })
    val couplingColor: Color get() = couplingColorTheme.resolved

    @UserParameter(
        label = "Spiking color",
        description = "Color used to highlight neurons and connections when spiking",
        tab = "Colors",
        order = 50
    )
    var spikingColorTheme by ThemeColorPreference(NetworkTheme.pair { it.spiking })
    val spikingColor: Color get() = spikingColorTheme.resolved

    @UserParameter(
        label = "Excitatory color",
        description = "Color for excitatory synapses (positive weights)",
        tab = "Colors",
        order = 60
    )
    var excitatorySynapseColorTheme by ThemeColorPreference(NetworkTheme.pair { it.excitatorySynapse })
    val excitatorySynapseColor: Color get() = excitatorySynapseColorTheme.resolved

    @UserParameter(
        label = "Inhibitory color",
        description = "Color for inhibitory synapses (negative weights)",
        tab = "Colors",
        order = 70
    )
    var inhibitorySynapseColorTheme by ThemeColorPreference(NetworkTheme.pair { it.inhibitorySynapse })
    val inhibitorySynapseColor: Color get() = inhibitorySynapseColorTheme.resolved

    @UserParameter(
        label = "Zero color",
        description = "Color for synapses with zero or near-zero weights",
        tab = "Colors",
        order = 80
    )
    var zeroWeightColorTheme by ThemeColorPreference(NetworkTheme.pair { it.zeroWeight })
    val zeroWeightColor: Color get() = zeroWeightColorTheme.resolved

    @UserParameter(
        label = "Weight matrix boundary color",
        description = "Color for weight matrix boundaries and outlines",
        tab = "Colors",
        order = 90
    )
    var weightMatrixBoundaryColorTheme by ThemeColorPreference(NetworkTheme.pair { it.weightMatrixBoundary })
    val weightMatrixBoundaryColor: Color get() = weightMatrixBoundaryColorTheme.resolved

    @UserParameter(
        label = "Synapse group arrow color",
        description = "Color for arrows indicating synapse group connections",
        tab = "Colors",
        order = 100
    )
    var synapseGroupArrowColorTheme by ThemeColorPreference(NetworkTheme.pair { it.groupArrow })
    val synapseGroupArrowColor: Color get() = synapseGroupArrowColorTheme.resolved

    @UserParameter(
        label = "Connector arrow color",
        description = "Color for arrows on weight matrices, tensor connectors, etc.",
        tab = "Colors",
        order = 110
    )
    var connectorArrowColorTheme by ThemeColorPreference(NetworkTheme.pair { it.connectorArrow })
    val connectorArrowColor: Color get() = connectorArrowColorTheme.resolved

    @UserParameter(
        label = "Receptive field trace color",
        description = "Color used to highlight receptive field traces on tensors and tensor connectors",
        tab = "Colors",
        order = 120
    )
    var receptiveFieldTraceColorTheme by ThemeColorPreference(NetworkTheme.pair { it.receptiveFieldTrace })
    val receptiveFieldTraceColor: Color get() = receptiveFieldTraceColorTheme.resolved

    @UserParameter(
        label = "Backward trace color",
        description = "Color used for backward receptive field trace boxes and connector highlights",
        tab = "Colors",
        order = 121
    )
    var backwardTraceColorTheme by ThemeColorPreference(NetworkTheme.pair { it.backwardTrace })
    val backwardTraceColor: Color get() = backwardTraceColorTheme.resolved

    @UserParameter(
        label = "Receptive field trace mode",
        description = "AUTO_NAVIGATE flips to the traced channel and shows boxes. " +
                "HIGHLIGHT_ALL always shows boxes without flipping. " +
                "HIGHLIGHT_MATCHED shows boxes only when viewing the correct channel.",
        tab = "GUI",
        order = 125
    )
    var receptiveFieldTraceMode by EnumPreference(ReceptiveFieldTraceMode.AUTO_NAVIGATE)

    @UserParameter(
        label = "Nudge amount",
        description = "Distance in pixels to move selected objects when using Shift + arrow keys",
        tab = "GUI",
        order = 10
    )
    var nudgeAmount by DoublePreference(2.0)

    @UserParameter(
        label = "Neuron activation decimal places",
        description = "Number of decimal places to display in neuron activation text",
        minimumValue = 0.0,
        tab = "GUI",
        order = 20
    )
    var neuronActivationDecimalPlaces by IntegerPreference(1)

    @UserParameter(
        label = "Show numeric overlays",
        description = "Show numeric values on neuron arrays, weight matrices, tensors, and connectors when zoomed in",
        tab = "GUI",
        order = 25
    )
    var showNumericOverlays by BooleanPreference(true)

    @UserParameter(
        label = "Show shape captions",
        description = "Show shapes as captions under tensors (channels × height × width), filter banks " +
                "(filters × channels × height × width), and weight matrices (rows × columns as displayed)",
        tab = "GUI",
        order = 24
    )
    var showShapeCaptions by BooleanPreference(true)

    @UserParameter(
        label = "Show synapse strength labels",
        description = "Show numeric strength values on individual synapses when zoomed in",
        tab = "GUI",
        order = 26
    )
    var showSynapseStrengthLabels by BooleanPreference(true)

    @UserParameter(
        label = "Outline value text",
        description = "Draw a background-colored halo around numeric labels on synapses, weight matrices, and other " +
                "overlays so they stay readable over any color. Turn off if the halo makes text look blurry, " +
                "for example on low-resolution displays.",
        tab = "GUI",
        order = 29
    )
    var outlineValueText by BooleanPreference(true)

    @UserParameter(
        label = "Synapse strength decimal places",
        description = "Number of decimal places to display in synapse strength labels",
        minimumValue = 0.0,
        tab = "GUI",
        order = 27
    )
    var synapseStrengthDecimalPlaces by IntegerPreference(2)

    @UserParameter(
        label = "Synapse label min screen size",
        description = "Minimum on-screen synapse circle diameter (in pixels) before a strength label is drawn",
        minimumValue = 1.0,
        tab = "GUI",
        order = 28
    )
    var synapseStrengthLabelMinScreenSize by IntegerPreference(28)

    @UserParameter(
        label = "Tooltip decimal places",
        description = "Number of decimal places to display in neuron tooltips",
        minimumValue = 0.0,
        tab = "GUI",
        order = 30
    )
    var tooltipDecimalPlaces by IntegerPreference(8)

    @UserParameter(
        label = "Min synapse size",
        description = "Minimum visual diameter for synapse circles (in pixels).",
        tab = "GUI",
        order = 40
    )
    var minWeightSize by IntegerPreference(7)

    @UserParameter(
        label = "Max synapse size",
        description = "Maximum visual diameter for synapse circles (in pixels).",
        tab = "GUI",
        order = 50
    )
    var maxWeightSize by IntegerPreference(10)

    @UserParameter(
        label = "Visibility threshold",
        description = "Hide individual synapses when synapse groups exceed this number.",
        tab = "GUI",
        order = 60
    )
    var synapseVisibilityThreshold by IntegerPreference(200)

    @UserParameter(
        label = "Wand radius",
        description = "Radius in pixels for the wand selection tool.",
        tab = "GUI",
        order = 70
    )
    var wandRadius by IntegerPreference(40)

    /**
     * The wand palette containing configured wand actions.
     * Not exposed as a @UserParameter since it has its own dedicated UI.
     * Stored in a file since it can exceed Java Preferences size limit.
     */
    var wandPalette: WandPalette
        get() = WandPaletteStorage.load()
        set(value) = WandPaletteStorage.save(value)

    @UserParameter(
        label = "Weight matrix target-source format",
        description = "If yes, each row corresponds to an output and each column corresponds to an input. " +
                "If no (source-target format), each row corresponds to an input and each column corresponds to an output.",
        tab = "GUI",
        order = 80)
    var weightMatrixTargetSource by BooleanPreference(true)

    @UserParameter(
        label = "Matrix image max width/height",
        description = "Maximum size of the weight matrix image in pixels in either dimension (i.e. width or height).",
        minimumValue = 1.0,
        maximumValue = 46340.0,
        tab = "GUI",
        order = 90
    )
    var weightMatrixImageMaxSize by IntegerPreference(1000)

    @UserParameter(
        label = "Default network time step",
        description = "Default time step for network simulation (in milliseconds).",
        minimumValue = 0.0,
        increment = .1,
        tab = "Model",
        order = 10
    )
    var defaultTimeStep by DoublePreference(.1)

    // Of course specific rules can have specific defaults
    @UserParameter(
        label = "Default learning rate",
        description = "Default learning rate for learning algorithms.",
        minimumValue = 0.0,
        increment = .1,
        tab = "Model",
        order = 20
    )
    var defaultLearningRate by DoublePreference(.1)

    @UserParameter(
        label = "Parallel network updates",
        description = "Update large networks on several processor cores at once. Small networks always update on one core.",
        tab = "Model",
        order = 30
    )
    var parallelUpdate by BooleanPreference(true)

    @UserParameter(
        label = "Default connection strategy",
        description = "Default method for connecting neurons when creating synapses. Applied when using the 1-3 trick (press 1 to set sources, then 3 to connect with this strategy).",
        tab = "Connections",
        order = 10
    )
    var connectionStrategy by ConnectionStrategyPreference(AllToAll())

    @UserParameter(
        label = "Weight randomizer",
        description = "Randomizer for all free weights, regardless of polarity. Applying it can change the polarity of a neuron.",
        showDetails = false,
        order = 10,
        tab = "Randomizers"
    )
    var weightRandomizer by ProbabilityDistributionPreference(NormalDistribution(0.0, 1.5))

    @UserParameter(
        label = "Excitatory randomizer",
        description = "Randomizer for all weights from polarized excitatory neurons. Applying it will not change the polarity of a neuron.",
        showDetails = false,
        order = 20,
        tab = "Randomizers"
    )
    var excitatoryRandomizer by ProbabilityDistributionPreference(UniformRealDistribution(0.0, 1.0))

    @UserParameter(
        label = "Inhibitory randomizer",
        description = "Randomizer for all weights from polarized inhibitory neurons. Applying it will not change the polarity of a neuron.",
        showDetails = false,
        order = 30,
        tab = "Randomizers"
    )
    var inhibitoryRandomizer by ProbabilityDistributionPreference(UniformRealDistribution(-1.0, 0.0))

    @UserParameter(
        label = "Activation randomizer",
        description = "Randomizer for initial neuron activation values.",
        showDetails = false,
        order = 40,
        tab = "Randomizers"
    )
    var activationRandomizer by ProbabilityDistributionPreference(NormalDistribution(0.0, 1.0))

    @UserParameter(
        label = "Bias randomizer",
        description = "Randomizer for all biases.",
        showDetails = false,
        order = 50,
        tab = "Randomizers"
    )
    var biasesRandomizer by ProbabilityDistributionPreference(NormalDistribution(0.0, 0.01))

    // Not currently exposing this with a user parameter since it's more of a convenience to remember between uses
    // of certain iteration dialogs.
    var numberOfIterations by IntegerPreference(10)

}
