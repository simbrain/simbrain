package org.simbrain.network.core

import org.simbrain.network.gui.dialogs.NetworkPreferences
import org.simbrain.network.gui.dialogs.NetworkPreferences.weightRandomizer
import org.simbrain.network.gui.nodes.ActivationSequenceProcessor
import org.simbrain.network.learningrules.StaticSynapseRule
import org.simbrain.network.learningrules.SynapseUpdateRule
import org.simbrain.network.spikeresponders.NonResponder
import org.simbrain.network.spikeresponders.SpikeResponder
import org.simbrain.network.spikeresponders.defaultSpikeResponder
import org.simbrain.network.util.EmptyMatrixData
import org.simbrain.network.util.MatrixDataHolder
import org.simbrain.util.*
import org.simbrain.util.propertyeditor.GuiEditable
import org.simbrain.util.stats.ProbabilityDistribution
import org.simbrain.workspace.Consumable
import org.simbrain.workspace.Producible
import smile.math.matrix.Matrix
import kotlin.math.min

/**
 * A dense weight matrix that connects a source and target [Layer] object. A default way of linking arbitrary
 * layers.
 *
 * Stored in a target-source format: The matrix has as many rows as the target layer and as many columns as the
 * source layer.
 * The matrix is multiplied by the source layer column to produce the output activations.
 *
 * Since in Simbrain the source layer is typically shown as a row already, it's easy to visualize
 * the rows of the weight matrix being dotted one at a time with the rows of the source layer, to
 * generate the target.
 *
 *A next good one might be Generic 3 objects.
 * In that one the central network is recurrent network and there is sparse input from the distributed olfactor inputs to the network.
 * The inputs work like agent trails, so you can say that. The simulations shows how networks develop cognitive maps of their environment.
 * Then in the “what to do” section you can tell them to run the sim, drag the mouse around the three objects and observe how a map develops in the map window.
 * When you get right on top of an object it labels the point with the corresponding object.
 * So you get a feel for how an agent develops a sense of an enviornment.
 * If it slows down you can press the eraser button in the map window to start mapping again.
 *
 */
class WeightMatrix(source: Layer, target: Layer) : Connector(source, target) {

    @UserParameter(label = "Increment amount", description = "Amount to increment weights by.", increment = .1, order = 20)
    var increment = .1

    /**
     * Whether weights can be changed by learning rules or not (they can still be manually updated).
     */
    @UserParameter(
        label = "Clamped",
        description = "If the weight matrix is clamped, local learning rules won't be applied.",
        order = 30)
    var clamped = false
        set(value) {
            field = value
            events.clampChanged.fire()
        }

    @UserParameter(label = "Learning rule", description = "Learning rule for updating weights.", order = 100)
    var learningRule: SynapseUpdateRule<*, *> = StaticSynapseRule()

    /** Whether [learningRule] changes the weights; a static rule leaves nothing to update. */
    val isLearning: Boolean get() = learningRule !is StaticSynapseRule

    /**
     * Only used if source connector's rule is spiking.
     */
    @UserParameter(label = "Spike responder", description = "Only used if source connector's rule is spiking.", showDetails = false, order = 200)
    var spikeResponder: SpikeResponder = NonResponder()
        set(value) {
            field = value
            spikeResponseData = value.createMatrixData(weights.nrow(), weights.ncol())
        }

    /**
     * Holds data for learning rule.
     */
    var learningRuleData: MatrixDataHolder by GuiEditable(
        initValue = EmptyMatrixData,
        order = 210,
        label = "Learning rule data",
        tab = "Data"
    )

    /**
     * Holds data for spike responder.
     */
    var spikeResponseData: MatrixDataHolder by GuiEditable(
        initValue = EmptyMatrixData,
        order = 220,
        label = "Spike responder data",
        tab = "Data",
        onUpdate = {
            val proposedDataHolder = widgetValue(::spikeResponder).createMatrixData(weights.nrow(), weights.ncol())
            if (widgetValue(::spikeResponseData)::class != proposedDataHolder::class) {
                refreshValue(proposedDataHolder)
            }
        }
    )

    /**
     * The weight matrix object. Overwriting this causes unexpected behavior in GUI elements so best practice is to
     * create a new matrix and copy its value to this one.
     */
    @get:Producible
    val weights: Matrix = Matrix(target.size, source.size)

    /**
     * Must stay the same shape as [weights]. A matrix of another shape, such as the transposed one older builds
     * saved after the weight matrix dialog was committed, is replaced by a zero matrix of the right shape rather
     * than left to fail on the next update.
     *
     * For reading: displaying, copying and saving it. Responses computed straight from the weights are written into
     * it on the first read after an update ([pendingPsrSource]). A spike responder that writes its entries in place
     * gets it from [materializePsrMatrix] instead, and anything else replaces it through this setter.
     */
    @UserParameter(label = "PSR matrix", description = "Post-synaptic response matrix.", order = 300, tab = "Data")
    override var psrMatrix: Matrix = Matrix(target.size, source.size)
        get() = synchronized(psrLock) {
            writePendingPsrs(field)
            field
        }
        set(value) = synchronized(psrLock) {
            pendingPsrSource = null
            invalidateDerivedPsrState()
            field = if (value.nrow() == weights.nrow() && value.ncol() == weights.ncol()) {
                value
            } else {
                Matrix(weights.nrow(), weights.ncol())
            }
        }

    /**
     * [psrMatrix], for a spike responder about to write its entries in place. The sums computed directly from the
     * weights, and state derived from the matrix (see [psrGeneration]), stop standing for it.
     */
    fun materializePsrMatrix(): Matrix = synchronized(psrLock) {
        psrMatrix.also { invalidateDerivedPsrState() }
    }

    /**
     * Counts the changes to [psrMatrix] that responses computed from the weights do not account for: replacing it,
     * or a spike responder writing its entries. State derived from the matrix, such as a [JumpAndDecay] trace,
     * records the count it was derived at and is stale once the count moves on.
     */
    @Transient
    @Volatile
    var psrGeneration = 0L
        private set

    private fun invalidateDerivedPsrState() {
        summedInputs = null
        psrGeneration++
    }

    /**
     * Guards the hand-off from [updatePSR] to [getSummedPSRs]. Reading [psrMatrix] fills it from [pendingPsrSource],
     * and the property editor, copying and saving read it off the update thread, so a read landing between the two
     * would otherwise leave the update summing a half-filled matrix.
     */
    @Transient
    private val psrLock = Any()

    /**
     * Summed inputs from the last update when they were computed from the weights directly (a matrix-vector product
     * for connectionist updates, the responding sources' weights for [SpikeResponder.sourceFactors]) rather than as
     * row sums of a filled [psrMatrix]. Null after a spike responder writes [psrMatrix] or it is replaced.
     */
    @Transient
    private var summedInputs: DoubleArray? = null

    /**
     * Per-source factors from the last update, either source activations (connectionist) or a spike responder's
     * [SpikeResponder.sourceFactors], whose per-weight responses (weight times factor) have not been written to
     * [psrMatrix] yet. Most targets only need the summed inputs, so [psrMatrix] is filled only when something reads it.
     */
    @Transient
    private var pendingPsrSource: DoubleArray? = null

    private fun writePendingPsrs(psrs: Matrix) {
        val factors = pendingPsrSource ?: return
        pendingPsrSource = null
        for (j in 0 until psrs.ncol()) {
            val factor = factors[j]
            for (i in 0 until psrs.nrow()) {
                psrs[i, j] = if (factor == 0.0) 0.0 else weights[i, j] * factor
            }
        }
    }

    /**
     * A binary matrix with 1s corresponding to entries of the weight matrix that are greater than 1 and thus
     * excitatory, and 0s otherwise. Used by [.getExcitatoryOutputs]
     */
    @Transient
    val excitatoryMask: Matrix

    /**
     * A binary matrix with 1s corresponding to entries of the weight matrix that are less than 1 and thus
     * inhibitory, and 0s otherwise. Used by [.getInhibitoryOutputs] }
     */
    @Transient
    val inhibitoryMask: Matrix

    /**
     * Construct the matrix.
     *
     * @param source source layer
     * @param target target layer
     */
    init {
        source.addOutgoingConnector(this)
        target.addIncomingConnector(this)

        excitatoryMask = Matrix(target.size, source.size)
        inhibitoryMask = Matrix(target.size, source.size)

        diagonalize()
        updateMasks()
        if (source.updateRule.activationIsVoltage) {
            spikeResponder = defaultSpikeResponder(source.updateRule)
        }
    }

    @get:Producible
    val weightArray: DoubleArray
        get() = weights.flatten()

    /**
     * Set the weights using a double array.
     */
    fun setWeights(newWeights: Array<DoubleArray>) {
        for (i in newWeights.indices) {
            for (j in newWeights[i].indices) {
                weights[i, j] = newWeights[i][j]
            }
        }
    }

    @Consumable
    fun setWeights(newWeights: DoubleArray) {
        val len = min(weights.size().toInt().toDouble(), newWeights.size.toDouble()).toInt()
        for (i in 0 until len) {
            weights[i / weights.ncol(), i % weights.ncol()] = newWeights[i]
        }
        updateMasks()
        events.updated.fire()
    }

    @Consumable
    fun setMatrixValues(otherWeightMatrix: Matrix?) {
        weights.copyFrom(otherWeightMatrix!!)
        updateMasks()
        events.updated.fire()
    }

    /**
     * Diagonalize the matrix.
     */
    fun diagonalize() {
        clear()
        val diag = Matrix.eye(target.size, source.size)
        weights.copyFrom(diag)
        updateMasks()
        events.updated.fire()
    }

    context(network: Network)
    override fun update() {
        if (clamped) {
            return
        }
        if (isLearning) {
            learningRule.apply(this, learningRuleData)
            updateMasks()
            events.updated.fire()
        }
    }


    override fun toggleClamping() {
        clamped = !clamped
    }

    /**
     * Prepare post-synaptic responses for consumption by target layers.
     *
     * Most targets read them summed, by calling [getSummedPSRs]. Without a spike responder the sums are computed
     * directly as a matrix-vector product, and [psrMatrix] is filled only if it is read. With a spike responder, the
     * responder writes [psrMatrix] and its rows are summed.
     * Some targets like [ActivationSequence] bypass the PSRMatrix and compute a matrix product directly.
     */
    context(network: Network)
    override fun updatePSR(): Unit = synchronized(psrLock) {
        if (spikeResponder is NonResponder) {

            val sourceActivations = if (source is ActivationSequenceProcessor) {
                // For activation sequence case, use the last row
                source.activations.row(source.activations.nrow() -1).toColumnVector()
            } else {
                // Default case of one neuron array to another
                source.activations
            }.let { activations ->
                // Some update rules apply a rule to source activations before they are multiplied by weights
                // If the target is a neuron collection we assume all neurons in the collection have the same update rule
                (target as? NeuronCollection)?.neuronList?.first()
                    ?.updateRule?.synapticInputModifier(activations)
                ?: activations
            }

            // The summed inputs are the matrix-vector product; the per-weight responses (each weight times its source
            // activation) are left for psrMatrix to fill if it is read
            val x = sourceActivations.col(0)
            val summed = DoubleArray(weights.nrow())
            weights.timesVectorInto(x, summed)
            pendingPsrSource = x
            summedInputs = summed

        } else {
            // Spiking case
            val factors = spikeResponder.sourceFactors(this)
            if (factors != null) {
                // Only sources with a nonzero factor contribute, so a step of a sparsely firing network visits a few
                // columns of the weights rather than all of them
                val summed = DoubleArray(weights.nrow())
                weights.timesSparseVectorInto(factors, summed)
                pendingPsrSource = factors
                summedInputs = summed
            } else {
                // A responder that just stopped using factors continues from the responses they stood for
                materializePsrMatrix()
                spikeResponder.apply(this, spikeResponseData)
            }
        }
    }

    override fun getSummedPSRs(): DoubleArray = synchronized(psrLock) { summedInputs?.copyOf() ?: psrMatrix.rowSums() }

    private fun updateExcitatoryMask() {
        for (i in 0 until weights.nrow()) {
            for (j in 0 until weights.ncol()) {
                val newVal = if ((weights[i, j] > 0)) 1 else 0
                excitatoryMask[i, j] = newVal.toDouble()
            }
        }
    }

    private fun updateInhibitoryMask() {
        for (i in 0 until weights.nrow()) {
            for (j in 0 until weights.ncol()) {
                val newVal = if ((weights[i, j] < 0)) 1 else 0
                inhibitoryMask[i, j] = newVal.toDouble()
            }
        }
    }

    override fun randomize(randomizer: ProbabilityDistribution?) {
        for (i in 0 until weights.nrow()) {
            for (j in 0 until weights.ncol()) {
                weights[i, j] = (randomizer ?: weightRandomizer).sampleDouble()
            }
        }
        updateMasks()
        events.updated.fire()
    }

    override fun increment() {
        weights.add(increment)
        updateMasks()
        events.updated.fire()
    }

    override fun decrement() {
        weights.sub(increment)
        updateMasks()
        events.updated.fire()
    }

    /**
     * Set all entries to 0.
     */
    fun hardClear() {
        weights.copyFrom(Matrix(weights.nrow(), weights.ncol()))
        events.updated.fire()
    }

    val sizeString get() = if (NetworkPreferences.weightMatrixTargetSource) {
        "${weights.nrow()}×${weights.ncol()}"
    } else {
        "${weights.ncol()}×${weights.nrow()}"
    }

    override fun toString(): String {
        return """
            Name: $displayName ($sizeString)
            Source: ${source.id}
            Target: ${target.id}""".trimIndent()
    }

    fun updateMasks() {
        updateExcitatoryMask()
        updateInhibitoryMask()
    }

    fun copyFrom(other: WeightMatrix) {
        this.weights.copyFrom(other.weights)
        this.excitatoryMask.copyFrom(other.excitatoryMask)
        this.inhibitoryMask.copyFrom(other.inhibitoryMask)
        materializePsrMatrix().copyFrom(other.psrMatrix)
        this.learningRuleData = other.learningRuleData.copy()
        this.spikeResponseData = other.spikeResponseData.copy()
    }
}
