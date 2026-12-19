package org.simbrain.network.core

import org.simbrain.network.events.NeuronArrayEvents
import org.simbrain.network.gui.dialogs.NetworkPreferences
import org.simbrain.network.gui.nodes.ActivationSequenceProcessor
import org.simbrain.network.trainers.StructuredProbe
import org.simbrain.network.updaterules.LinearRule
import org.simbrain.network.updaterules.NeuronUpdateRule
import org.simbrain.network.updaterules.interfaces.DifferentiableUpdateRule
import org.simbrain.network.util.MatrixDataHolder
import org.simbrain.network.util.ScalarDataHolder
import org.simbrain.network.util.SpikingMatrixData
import org.simbrain.util.*
import org.simbrain.util.math.SimbrainMath
import org.simbrain.util.propertyeditor.EditableObject
import org.simbrain.util.propertyeditor.GuiEditable
import org.simbrain.util.stats.ProbabilityDistribution
import org.simbrain.workspace.AttributeComponent
import org.simbrain.workspace.AttributeContainer
import org.simbrain.workspace.Consumable
import org.simbrain.workspace.Producible
import smile.math.matrix.Matrix
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A "neuron array" backed by a Smile Matrix. Stored as a column vector.
 */
class NeuronArray(inputSize: Int) : ArrayLayer(inputSize), EditableObject, AttributeContainer {

    override var updateRule: NeuronUpdateRule<ScalarDataHolder, MatrixDataHolder> by GuiEditable(
        initValue = LinearRule(),
        order = 100,
        tab = "Update rule",
        typeMapProvider = NeuronUpdateRule<*, *>::getNeuronArrayTypeMap,
        setter = {
            val typeChanged = field::class != it::class
            field = it
            if (typeChanged) {
                dataHolder = it.createMatrixData(size)
            }
            events.updated.fire()
        }
    )

    /**
     * Holds data for prototype rule.
     */
    var dataHolder: MatrixDataHolder by GuiEditable(
        label = "State variables",
        initValue = updateRule.createMatrixData(inputSize),
        order = 99,
        onUpdate = {
            val proposedDataHolder = widgetValue(::updateRule).createMatrixData(size)
            if (widgetValue(::dataHolder)::class != proposedDataHolder::class) {
                refreshValue(proposedDataHolder)
            }
        }
    )

    /**
     * Array to hold activation values. These are also the outputs that are consumed by
     * other network components via [Layer]. A column vector.
     */
    @UserParameter(label = "Activations", description = "Neuron activations", order = 1)
    @get:Producible
    override var activations: Matrix = Matrix(inputSize, 1)
        set(newActivations) {
            field.copyFrom(newActivations)
            events.updated.fire()
        }

    @UserParameter(label = "Label array", description = "Labels for each neuron", order = 2)
    var labelArray: Array<String> = Array(inputSize) { "$it" }
        set(value) {
            value.copyInto(field)
            events.visualPropertiesChanged.fire()
            field = value
            events.labelArrayChanged.fire()
        }

    /**
     * One entry per component of the array, named by [labelArray]. The array is a fixed-size vector whose
     * components have no identity of their own, so the position serves as the key.
     */
    val attributeComponents: List<AttributeComponent>
        get() = labelArray.mapIndexed { index, label -> AttributeComponent("$index", label) }

    @get:Producible
    @UserParameter("Bias array", "Biases", order = 3)
    override var biases: Matrix = Matrix(inputSize, 1)
        set(newBiases) {
            field.copyFrom(newBiases)
            events.updated.fire()
        }

    @UserParameter(label = "Use layer norm", description = "Whether to use layer normalization", order = 4)
    var useLayerNorm = false

    @get:Producible
    override val biasArray: DoubleArray
        get() = biases.toDoubleArray()

    /**
     * see [NeuronCollection.spikes]
     */
    @get:Producible(arrayComponentsMethod = "getAttributeComponents")
    override val spikes: DoubleArray
        get() = (dataHolder as? SpikingMatrixData)?.spikes?.map { if (it) 1.0 else 0.0 }?.toDoubleArray() ?: DoubleArray(
            size
        )

    /**
     * Render an image showing each activation when true.
     */
    @UserParameter(
        label = "Show activations",
        description = "Whether to show activations as a pixel image",
        tab = "GUI",
        order = 4)
    var isRenderActivations = true

    @UserParameter(
        label = "Grid mode",
        description = "If true, show activations as a grid, otherwise show them as a line",
        tab = "GUI",
        order = 10
    )
    var gridMode = false
        set(value) {
            field = value
            events.visualPropertiesChanged.fire()
        }

    @UserParameter(
        label = "Grid columns",
        description = "Number of cells per grid line in grid mode. 0 picks a square grid. With a vertical layout " +
                "the grid is transposed, so this counts rows.",
        minimumValue = 0.0,
        tab = "GUI",
        order = 11
    )
    var gridColumns = 0
        set(value) {
            field = value.coerceAtLeast(0)
            events.visualPropertiesChanged.fire()
        }

    @UserParameter(
        label = "Circle mode",
        description = "If true, show activations as neuron circles",
        tab = "GUI",
        order = 12
    )
    var circleMode = false
        set(value) {
            field = value
            events.visualPropertiesChanged.fire()
        }

    @UserParameter(
        label = "Circle spacing X",
        description = "Horizontal centre-to-centre distance between neuron circles in circle mode",
        minimumValue = 1.0,
        tab = "GUI",
        order = 13
    )
    var circleSpacingX = DEFAULT_CIRCLE_SPACING
        set(value) {
            field = value
            events.visualPropertiesChanged.fire()
        }

    @UserParameter(
        label = "Circle spacing Y",
        description = "Vertical centre-to-centre distance between neuron circles in circle mode",
        minimumValue = 1.0,
        tab = "GUI",
        order = 14
    )
    var circleSpacingY = DEFAULT_CIRCLE_SPACING
        set(value) {
            field = value
            events.visualPropertiesChanged.fire()
        }

    @UserParameter(
        label = "Vertical layout",
        description = "If true, orient the array vertically, otherwise horizontally",
        tab = "GUI",
        order = 20
    )
    var verticalLayout = false
        set(value) {
            field = value
            events.visualPropertiesChanged.fire()
        }

    @UserParameter(
        label = "Biases visible",
        description = "If true, show biases.",
        tab = "GUI",
        order = 30)
    var isShowBias = false
        set(showBias) {
            field = showBias
            events.visualPropertiesChanged.fire()
        }

    /**
     * The grid the activations are laid out in when drawn: a single column for a vertical array, a single row
     * for a horizontal one, and in grid mode either a square or lines of [gridColumns] cells. A grid need not
     * have exactly [size] cells, so the last line may be partly empty.
     *
     * Lives here rather than in the node because the modes it reads do, and because anything mimicking
     * this array's appearance needs the same answer.
     */
    val displayColumns: Int
        get() = when {
            gridMode -> if (isGridTransposed) gridLineCount else gridLineLength
            verticalLayout -> 1
            else -> size
        }

    val displayRows: Int
        get() = when {
            gridMode -> if (isGridTransposed) gridLineLength else gridLineCount
            verticalLayout -> size
            else -> 1
        }

    private val gridLineLength: Int
        get() = if (gridColumns > 0) min(gridColumns, max(size, 1)) else ceil(sqrt(size.toDouble())).toInt()

    private val gridLineCount: Int
        get() = ceil(size.toDouble() / max(gridLineLength, 1)).toInt()

    /**
     * A grid with an explicit [gridColumns] follows [verticalLayout] by filling columns top to bottom rather
     * than rows left to right. The automatic square grid ignores orientation, as it always has, so saved
     * image-like arrays do not flip.
     */
    val isGridTransposed: Boolean
        get() = gridMode && verticalLayout && gridColumns > 0

    /** The row and column at which the neuron with the given index is drawn. */
    fun displayCellOf(index: Int): Pair<Int, Int> = when {
        isGridTransposed -> (index % displayRows) to (index / displayRows)
        else -> (index / displayColumns) to (index % displayColumns)
    }

    /** The index of the neuron drawn at the given cell, or null for an empty cell of a partly filled grid. */
    fun indexAtDisplayCell(row: Int, col: Int): Int? {
        if (row !in 0 until displayRows || col !in 0 until displayColumns) return null
        val index = if (isGridTransposed) col * displayRows + row else row * displayColumns + col
        return index.takeIf { it < size }
    }

    /**
     * Per-neuron values rearranged into the row-major order an image of [displayColumns] by [displayRows]
     * expects, with [empty] in cells that hold no neuron. Returns [values] itself unless the grid is transposed.
     */
    fun toDisplayOrder(values: DoubleArray, empty: Double = 0.0): DoubleArray {
        if (!isGridTransposed) return values
        val cols = displayColumns
        return DoubleArray(displayRows * cols) { cell ->
            indexAtDisplayCell(cell / cols, cell % cols)?.let { values.getOrNull(it) } ?: empty
        }
    }

    fun toDisplayOrder(values: BooleanArray): BooleanArray {
        if (!isGridTransposed) return values
        val cols = displayColumns
        return BooleanArray(displayRows * cols) { cell ->
            indexAtDisplayCell(cell / cols, cell % cols)?.let { values.getOrNull(it) } ?: false
        }
    }

    @Transient
    override var events: NeuronArrayEvents = NeuronArrayEvents()

    @Transient
    var incomingFlattenConnectors: MutableList<FlattenConnector> = mutableListOf()

    fun addIncomingFlattenConnector(connector: FlattenConnector) {
        incomingFlattenConnectors.add(connector)
    }

    fun removeIncomingFlattenConnector(connector: FlattenConnector) {
        incomingFlattenConnectors.remove(connector)
    }

    context(network: Network)
    override fun accumulateInputs() {
        super.accumulateInputs()
        incomingFlattenConnectors.forEach { it.propagate() }
    }

    init {
        randomize()
    }

    /**
     * Make a deep copy of this array.
     */
    override fun copy(): NeuronArray {
        val copy = NeuronArray(size)
        copy.copyFrom(this)
        return copy
    }

    fun copyFrom(other: NeuronArray) {
        commonCopyFrom(other)
        this.labelArray = other.labelArray.copyOf()
        this.location = other.location
        this.gridMode = other.gridMode
        this.gridColumns = other.gridColumns
        this.circleSpacingX = other.circleSpacingX
        this.circleSpacingY = other.circleSpacingY
        this.circleMode = other.circleMode
        this.verticalLayout = other.verticalLayout
        this.activations.copyFrom(other.activations)
        this.biases.copyFrom(other.biases)
        this.updateRule = other.updateRule
        this.dataHolder = other.dataHolder.copy()
    }

    @get:Producible(arrayComponentsMethod = "getAttributeComponents")
    @set:Consumable
    override var activationArray: DoubleArray
        get() = activations.toDoubleArray()
        set(value) {
            activations.copyFrom(value, allowShapeMismatch = true)
            events.updated.fire()
        }

    override fun randomize(randomizer: ProbabilityDistribution?) {
        activations = (randomizer?:NetworkPreferences.activationRandomizer).sampleDouble(size).toColumnVector()
        events.updated.fire()
    }

    override val name: String
        get() = "Neuron array"

    /**
     * Offset this neuron array
     *
     * @param offsetX x offset for translation.
     * @param offsetY y offset for translation.
     */
    fun offset(offsetX: Double, offsetY: Double) {
        setLocation(locationX + offsetX, locationY + offsetY)
        events.updated.fire()
    }

    /**
     * Since Neuron Array is immutable, this object will be used in the creation dialog.
     */
    class CreationTemplate : NetworkModelTemplate, AttachedModelTemplate<NeuronArray> {
        /**
         * Size of the neuron array.
         */
        @UserParameter(label = "Nodes", description = "Number of nodes", order = 1)
        var numNodes = 100

        /**
         * Add a neuron array to network created from field values which should be setup by an Annotated Property
         * Editor.
         *
         * @param network the network this neuron array adds to
         * @return the created neuron array
         */
        fun create(): NeuronArray {
            require(numNodes > 0) { "A neuron array needs 1 or more nodes." }
            return NeuronArray(numNodes)
        }

        override fun create(network: Network) = create()

        /** An array that [source] feeds, with the weight matrix between the two. */
        override fun create(source: NeuronArray): List<NetworkModel> = sizedToFit {
            requireRoomFor(numNodes, source.size)
            val target = create()
            target.placeAfter(source)
            val weights = connecting({ source.outgoingConnectors.removeAll { it.target === target } }) {
                WeightMatrix(source, target)
            }
            listOf(target, weights)
        }

        override val name = "Neuron array"

    }

    context(network: Network)
    override fun update() {
        if (isClamped) {
            inputs.fill(0.0)
            return
        }
        updateRule.apply(this, dataHolder)
        if (useLayerNorm) {
            activations = activations.layerNormByColumn()
        }
        inputs.fill(0.0) // clear inputs
        events.updated.fire()
    }

    @Consumable
    override fun setActivations(activations: DoubleArray) {
        this.activations = Matrix.column(activations)
    }

    /**
     * Set all activations in the array to the specified value.
     */
    fun fillActivations(value: Double) {
        this.activations.setColConstant(0, value)
    }


    fun fireLocationChange() {
        events.locationChanged.fire()
    }

    override fun toString(): String {
        return """
            Name: $displayName ($sizeDescription)
            Activations: ${Utils.getTruncatedArrayString(activationArray, 10)}
        """.trimIndent()
    }

    override fun clear() {
        activations.setColConstant(0, 0.0)
        inputs.setColConstant(0, 0.0)
        events.updated.fire()
    }

    override suspend fun delete(): List<NetworkModel> {
        val connectors = LinkedHashSet<NetworkModel>(incomingConnectors + outgoingConnectors + incomingFlattenConnectors)
        connectors.forEach { it.delete() }
        events.deleted.fire(this)
        return buildList {
            add(this@NeuronArray)
            addAll(connectors)
        }
    }

    fun hardClear() {
        clear()
        biases.setColConstant(0,0.0)
    }

    override fun increment() {
        activations.add(increment)
        events.updated.fire()
    }

    override fun decrement() {
        activations.sub(increment)
        events.updated.fire()
    }

    /**
     * Apply derivative to error signal and accumulate bias updates
     */
    override fun processError(
        error: Matrix,
        signalSource: Layer,
        biasesAccumulator: HashMap<Layer, Matrix>,
        rawMatrixAccumulator: HashMap<Matrix, Matrix>,
        probe: StructuredProbe?
    ): Matrix {

        if (signalSource is ActivationSequenceProcessor) {
            throw UnsupportedOperationException("ActivationSequenceProcessor not supported")
        }

        val processErrorProbe = probe?.createMapProbe("processError")

        (updateRule as? DifferentiableUpdateRule)?.getDerivative(inputs)?.let { deriv ->
            processErrorProbe?.write("deriv", deriv)
            error.mul(deriv)
        }

        processErrorProbe?.write("error") { error.clone() }

        // The scaled error signal is used for bias update
        biasesAccumulator.getOrPut(this) {
            Matrix(size, 1)
        }.add(error)

        return error
    }

    /**
     * See [org.simbrain.workspace.serialization.WorkspaceComponentDeserializer]
     */
    override fun readResolve(): Any {
        events = NeuronArrayEvents()
        // Arrays saved before circle spacing existed deserialize it as zero
        if (circleSpacingX <= 0.0) circleSpacingX = DEFAULT_CIRCLE_SPACING
        if (circleSpacingY <= 0.0) circleSpacingY = DEFAULT_CIRCLE_SPACING
        return this
    }

    /**
     * For each incoming psr matrix, filter out entries that correspond to excitatory synapses and return the sum of those for
     * each row (i.e. a vector of excitatory inputs; summed PSRs for each “dendrite”).
     */
    val excitatoryInputs: DoubleArray
        get() = incomingConnectors
            .filterIsInstance<WeightMatrix>()
            .map { it.psrMatrix.clone().mul(it.excitatoryMask).rowSums() }
            .reduceOrNull { base, add -> SimbrainMath.addVector(base, add) }
            ?: DoubleArray(size)

    /**
     * For each incoming psr matrix, filter out entries that correspond to inhibitory synapses and return the sum of those for
     * each row (i.e. a vector of inhibitory inputs; summed PSRs for each “dendrite”).
     */
    val inhibitoryInputs: DoubleArray
        get() = incomingConnectors
            .filterIsInstance<WeightMatrix>()
            .map { it.psrMatrix.clone().mul(it.inhibitoryMask).rowSums() }
            .reduceOrNull { base, add -> SimbrainMath.addVector(base, add) }
            ?: DoubleArray(size)

    companion object {
        /** Centre-to-centre spacing of the circles drawn in circle mode, unless overridden per array. */
        const val DEFAULT_CIRCLE_SPACING = 50.0
    }
}
