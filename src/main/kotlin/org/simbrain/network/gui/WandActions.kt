/**
 * The actions a wand stroke can apply to the models it passes over, each with its own parameters, undo handling and,
 * where one exists, an opposite action for the wand palette to offer as the secondary.
 */
package org.simbrain.network.gui

import kotlinx.coroutines.awaitAll
import org.simbrain.network.connections.AllToAll
import org.simbrain.network.connections.ConnectionStrategy
import org.simbrain.network.connections.getNeuronsInRadius
import org.simbrain.network.core.NetworkModel
import org.simbrain.network.core.Neuron
import org.simbrain.network.core.Synapse
import org.simbrain.network.core.addToNetwork
import org.simbrain.network.gui.dialogs.NetworkPreferences
import org.simbrain.util.UserParameter
import org.simbrain.util.propertyeditor.CopyableObject
import org.simbrain.util.propertyeditor.EditableObject
import org.simbrain.util.propertyeditor.GuiEditable
import org.simbrain.util.stats.ProbabilityDistribution
import org.simbrain.util.stats.distributions.UniformRealDistribution
import java.awt.Color

/**
 * Base class for wand actions. Wand actions are applied to network models as the wand is dragged over them.
 * Each action can have its own configuration parameters and color.
 * Implementations should check the model type and handle appropriately.
 */
abstract class WandAction : CopyableObject {

    /**
     * Single letter displayed on the toolbar button when this action is selected.
     */
    @UserParameter(label = "Letter", description = "Single letter shown on toolbar button", order = 999)
    open var letter: String = "W"

    /**
     * Color used for the wand cursor when this action is active.
     */
    @UserParameter(label = "Color", description = "Wand cursor color for this action", order = 1000)
    open var color: Color = Color.YELLOW

    /**
     * Radius of the wand effect area in pixels.
     */
    @UserParameter(label = "Radius", description = "Radius of the wand effect in pixels", minimumValue = 1.0, order = 1001)
    open var radius: Int = 40

    /**
     * Short description shown in the palette.
     */
    abstract val description: String

    /**
     * Apply this action to a network model.
     * Implementations should check the model type and handle appropriately.
     * @param model The network model to operate on
     * @param networkPanel Access to network panel for selection, undo tracking, etc.
     * @param undoState Map to store original values for undo support
     */
    abstract suspend fun apply(model: NetworkModel, networkPanel: NetworkPanel, undoState: MutableMap<Any, Any?>)

    /**
     * Apply this action to a single pixel of a neuron array or weight matrix. Default is no-op;
     * actions whose semantics generalize to per-cell values (e.g. [AdjustValueAction]) should
     * override. The wand handler dispatches this in addition to [apply] for every drag step.
     */
    open suspend fun applyToPixel(pixel: PixelTarget, networkPanel: NetworkPanel, undoState: MutableMap<Any, Any?>) {}

    /**
     * Called when wand drag starts. Override to capture initial state for undo.
     */
    open fun beginAction(networkPanel: NetworkPanel) {}

    /**
     * Called when wand drag ends. Override to finalize undo action.
     * @param undoState Map containing original values captured during apply calls
     */
    open fun endAction(networkPanel: NetworkPanel, undoState: Map<Any, Any?>) {}

    /**
     * Create undo description for this action.
     */
    open fun undoDescription(count: Int): String = "Wand: $description on $count items"

    /**
     * A new action that takes back what this one does, with the same brush size, or null if this action has no
     * such opposite. It is what the wand palette suggests as the secondary action while this one is selected.
     */
    open fun opposite(): WandAction? = null

    /**
     * Whether this action does to a model exactly what [other] does, whatever their letters, colors and brush sizes.
     */
    open fun hasSameEffectAs(other: WandAction): Boolean = this === other

    override fun getTypeList(): List<Class<out CopyableObject>> = listOf(
        AdjustValueAction::class.java,
        ForceSpikeAction::class.java,
        ConnectFromSourceAction::class.java,
        ConnectToNeighborsAction::class.java,
        PruneWeightsAction::class.java,
    )
}

/**
 * Sealed class for targets that can be adjusted by [AdjustValueAction].
 * Each target knows how to get/set a value and its bounds from a [NetworkModel].
 */
sealed class AdjustValueTarget : EditableObject {
    /** Check if this target applies to the given model */
    abstract fun matches(model: NetworkModel): Boolean
    /** Get the current value from the model */
    abstract fun getValue(model: NetworkModel): Double
    /** Set the value on the model */
    abstract fun setValue(model: NetworkModel, value: Double)
    /** Get the lower and upper bounds for the model */
    abstract fun getBounds(model: NetworkModel): Pair<Double, Double>
    /** Description for this target type */
    abstract val targetName: String

    /** Target neuron activations */
    object NeuronActivation : AdjustValueTarget() {
        override fun matches(model: NetworkModel) = model is Neuron
        override fun getValue(model: NetworkModel) = (model as Neuron).activation
        override fun setValue(model: NetworkModel, value: Double) { (model as Neuron).activation = value }
        override fun getBounds(model: NetworkModel) = (model as Neuron).let { it.lowerBound to it.upperBound }
        override val targetName = "activation"
        override val name: String get() = "Neuron activation"
    }

    /** Target synapse strengths (weights) */
    object SynapseStrength : AdjustValueTarget() {
        override fun matches(model: NetworkModel) = model is Synapse
        override fun getValue(model: NetworkModel) = (model as Synapse).strength
        override fun setValue(model: NetworkModel, value: Double) { (model as Synapse).strength = value }
        override fun getBounds(model: NetworkModel) = (model as Synapse).let { it.lowerBound to it.upperBound }
        override val targetName = "strength"
        override val name: String get() = "Synapse strength"
    }
}

/**
 * Sealed class for value operations. Each subclass defines how to combine
 * the target value with the current value.
 */
sealed class AdjustValueOperation : EditableObject {
    abstract fun apply(currentValue: Double, targetValue: Double): Double
    abstract val verb: String

    /** Replace the value with the target value */
    object Set : AdjustValueOperation() {
        override fun apply(currentValue: Double, targetValue: Double) = targetValue
        override val verb = "Set"
        override val name: String get() = "Set"
    }

    /** Add the target value to the current value */
    object Add : AdjustValueOperation() {
        override fun apply(currentValue: Double, targetValue: Double) = currentValue + targetValue
        override val verb = "Add"
        override val name: String get() = "Add"
    }
}

/**
 * Sealed class for determining the value amount. Each subclass encapsulates
 * its own parameters and computation logic.
 */
sealed class AdjustValueAmount : CopyableObject {
    abstract fun computeValue(lower: Double, upper: Double): Double
    abstract val description: String

    /** Whether this is zero: the value zero, or the relative amount that is zero wherever the bounds allow it. */
    val isZero: Boolean
        get() = (this as? Value)?.value == 0.0 || (this as? Relative)?.relativeValue == 0.0

    /** Whether this gives the same value as [other] for any bounds. No two random amounts do. */
    fun isSameAs(other: AdjustValueAmount): Boolean = when (this) {
        is UpperBound -> other is UpperBound
        is LowerBound -> other is LowerBound
        is Value -> other is Value && value == other.value
        is Relative -> other is Relative && relativeValue == other.relativeValue
        is Random -> false
    }

    override fun getTypeList() = listOf(
        UpperBound::class.java,
        LowerBound::class.java,
        Value::class.java,
        Relative::class.java,
        Random::class.java
    )

    /** Use the upper bound */
    class UpperBound : AdjustValueAmount(), EditableObject {
        override fun computeValue(lower: Double, upper: Double) = upper
        override val description = "upper bound"
        override val name: String get() = "Upper bound"
        override fun copy() = UpperBound()
    }

    /** Use the lower bound */
    class LowerBound : AdjustValueAmount(), EditableObject {
        override fun computeValue(lower: Double, upper: Double) = lower
        override val description = "lower bound"
        override val name: String get() = "Lower bound"
        override fun copy() = LowerBound()
    }

    /** Use a custom fixed value */
    class Value(value: Double = 1.0) : AdjustValueAmount(), EditableObject {
        var value by GuiEditable(
            initValue = value,
            label = "Value",
            description = "The absolute value to use"
        )
        override fun computeValue(lower: Double, upper: Double) = this.value
        override val description get() = "$value"
        override val name: String get() = "Value"
        override fun copy() = Value(value)
    }

    /**
     * Use a value relative to bounds.
     * -1 = lower bound, 1 = upper bound, 0 = zero (clamped to bounds if outside range).
     */
    class Relative(relativeValue: Double = 0.0) : AdjustValueAmount(), EditableObject {
        var relativeValue by GuiEditable(
            initValue = relativeValue,
            min = -1.0,
            max = 1.0,
            increment = 0.1,
            label = "Relative value",
            description = "Value from -1 (lower bound) to 1 (upper bound), with 0 = zero"
        )

        override fun computeValue(lower: Double, upper: Double): Double {
            val zeroPoint = 0.0.coerceIn(lower, upper)
            return if (relativeValue <= 0) {
                zeroPoint + relativeValue * (zeroPoint - lower)
            } else {
                zeroPoint + relativeValue * (upper - zeroPoint)
            }
        }

        override val description get() = "relative $relativeValue"
        override val name: String get() = "Relative"
        override fun copy() = Relative(relativeValue)
    }

    /** Use a random value from a probability distribution */
    class Random(randomizer: ProbabilityDistribution = UniformRealDistribution(-1.0, 1.0)) : AdjustValueAmount(), EditableObject {
        var randomizer by GuiEditable(
            initValue = randomizer,
            label = "Randomizer",
            description = "Probability distribution for random values",
            showDetails = false
        )
        override fun computeValue(lower: Double, upper: Double) = randomizer.sampleDouble()
        override val description get() = "random (${randomizer.name})"
        override val name: String get() = "Random"
        override fun copy() = Random(randomizer.copy())
    }
}

/**
 * Unified action for adjusting values on network models (neurons or synapses).
 * Combines activate, inhibit, set-to-value, and randomize into a single configurable action.
 *
 * Examples:
 * - Activate neuron: AdjustValueAction(target = NeuronActivation, amount = UpperBound())
 * - Set synapse weight: AdjustValueAction(target = SynapseStrength, amount = Value(0.5))
 * - Randomize: AdjustValueAction(amount = Random())
 * - Increment: AdjustValueAction(amount = Value(0.1), operation = Add)
 */
class AdjustValueAction(
    amount: AdjustValueAmount = AdjustValueAmount.UpperBound(),
    operation: AdjustValueOperation = AdjustValueOperation.Set,
    target: AdjustValueTarget = AdjustValueTarget.NeuronActivation
) : WandAction(), EditableObject {

    /**
     * How to determine the value.
     */
    var amount by GuiEditable(
        initValue = amount,
        label = "Amount",
        description = "How to determine the value",
        order = 10
    )

    /**
     * The operation to perform: Set replaces the value, Add adds to it.
     */
    var operation by GuiEditable(
        initValue = operation,
        label = "Operation",
        description = "Set replaces value, Add adds to current value",
        order = 20
    )

    /**
     * What to target: neuron activation or synapse strength.
     */
    var target by GuiEditable(
        initValue = target,
        label = "Target",
        description = "What property to adjust",
        order = 30
    )

    /**
     * Whether to clamp the result within the bounds.
     */
    var clampToBounds by GuiEditable(
        initValue = false,
        label = "Clamp to bounds",
        description = "If true, result is clamped to lower and upper bounds",
        order = 50
    )

    override val description: String
        get() = "${operation.verb} ${target.targetName} ${amount.description}"

    override var letter: String = "A"
    override var color: Color = Color(255, 230, 0, 220)  // Yellow

    override suspend fun apply(model: NetworkModel, networkPanel: NetworkPanel, undoState: MutableMap<Any, Any?>) {
        if (!target.matches(model)) return
        undoState.putIfAbsent(model, target.getValue(model))

        val (lower, upper) = target.getBounds(model)
        val targetValue = amount.computeValue(lower, upper)
        val currentValue = target.getValue(model)
        val newValue = operation.apply(currentValue, targetValue)

        target.setValue(model, if (clampToBounds) newValue.coerceIn(lower, upper) else newValue)
    }

    override suspend fun applyToPixel(pixel: PixelTarget, networkPanel: NetworkPanel, undoState: MutableMap<Any, Any?>) {
        val targetMatches = when (target) {
            is AdjustValueTarget.NeuronActivation -> pixel.isActivation
            is AdjustValueTarget.SynapseStrength -> !pixel.isActivation
        }
        if (!targetMatches) return
        undoState.putIfAbsent(pixel, pixel.read())

        val (lower, upper) = pixel.bounds()
        val targetValue = amount.computeValue(lower, upper)
        val currentValue = pixel.read()
        val newValue = operation.apply(currentValue, targetValue)
        pixel.write(if (clampToBounds) newValue.coerceIn(lower, upper) else newValue)
        pixel.fireUpdated()
    }

    override fun endAction(networkPanel: NetworkPanel, undoState: Map<Any, Any?>) {
        if (undoState.isEmpty()) return

        @Suppress("UNCHECKED_CAST")
        val neuronDiffs = undoState.filterKeys { it is Neuron } as Map<Neuron, Double>
        @Suppress("UNCHECKED_CAST")
        val synapseDiffs = undoState.filterKeys { it is Synapse } as Map<Synapse, Double>
        @Suppress("UNCHECKED_CAST")
        val pixelDiffs = undoState.filterKeys { it is PixelTarget } as Map<PixelTarget, Double>

        val totalCount = neuronDiffs.size + synapseDiffs.size + pixelDiffs.size
        if (totalCount > 0) {
            val neuronRedos = neuronDiffs.keys.associateWith { it.activation }
            val synapseRedos = synapseDiffs.keys.associateWith { it.strength }
            val pixelRedos = pixelDiffs.keys.associateWith { it.read() }

            networkPanel.undoManager.addUndoableAction(
                description = undoDescription(totalCount),
                undo = {
                    neuronDiffs.forEach { (neuron, prev) -> neuron.activation = prev }
                    synapseDiffs.forEach { (synapse, prev) -> synapse.strength = prev }
                    pixelDiffs.forEach { (pixel, prev) -> pixel.write(prev) }
                    pixelDiffs.keys.fireUpdatedOncePerModel()
                },
                redo = {
                    neuronRedos.forEach { (neuron, redo) -> neuron.activation = redo }
                    synapseRedos.forEach { (synapse, redo) -> synapse.strength = redo }
                    pixelRedos.forEach { (pixel, redo) -> pixel.write(redo) }
                    pixelDiffs.keys.fireUpdatedOncePerModel()
                }
            )
        }
    }

    override fun copy(): CopyableObject = AdjustValueAction(
        amount.copy() as AdjustValueAmount,
        operation,
        target
    ).also {
        it.letter = letter
        it.color = color
        it.radius = radius
        it.clampToBounds = clampToBounds
    }

    /**
     * Adding a fixed amount is taken back by adding its negative, and setting a value by setting zero. Setting
     * activations to zero is itself taken back by setting them to their upper bound, so that the wand's usual pair
     * of drawing and erasing are each other's opposites. Setting strengths to zero has no opposite, there being no
     * one strength it erased. Nor has adding a random amount or one that depends on the bounds: a relative amount
     * is scaled differently below zero than above it, so its negative takes back a different amount.
     */
    override fun opposite(): WandAction? {
        val amount = amount
        val setsZero = operation is AdjustValueOperation.Set && amount.isZero
        val opposite = when {
            operation is AdjustValueOperation.Add && amount is AdjustValueAmount.Value ->
                if (amount.value > 0) decrement(amount.value) else increment(-amount.value)
            operation is AdjustValueOperation.Add -> return null
            setsZero && target is AdjustValueTarget.NeuronActivation -> activate()
            setsZero -> return null
            target is AdjustValueTarget.SynapseStrength -> synapseStrength(0.0).apply {
                letter = "W0"
                color = Color(150, 150, 150, 220)
            }
            else -> setValue(0.0)
        }
        return opposite.also {
            it.target = target
            it.radius = radius
            it.clampToBounds = clampToBounds
        }
    }

    override fun hasSameEffectAs(other: WandAction): Boolean = other is AdjustValueAction
            && target === other.target
            && operation === other.operation
            && clampToBounds == other.clampToBounds
            && amount.isSameAs(other.amount)

    override val name: String get() = "Adjust value"

    companion object {
        /** Convenience factory for activate action (set neuron to upper bound) */
        fun activate() = AdjustValueAction().apply {
            letter = "A"
            color = Color(255, 230, 0, 220)  // Yellow
        }

        /** Convenience factory for inhibit action (set neuron to lower bound) */
        fun inhibit() = AdjustValueAction(
            amount = AdjustValueAmount.LowerBound()
        ).apply {
            letter = "I"
            color = Color(100, 100, 255, 220)  // Blue
        }

        /** Convenience factory for set-to-value action */
        fun setValue(v: Double = 0.0) = AdjustValueAction(
            amount = AdjustValueAmount.Value(v)
        ).apply {
            letter = "S"
            color = Color(150, 150, 150, 220)  // Gray
        }

        /** Convenience factory for relative value action (-1 = lower, 0 = zero, 1 = upper) */
        fun setRelative(rel: Double = 0.0) = AdjustValueAction(
            amount = AdjustValueAmount.Relative(rel.coerceIn(-1.0, 1.0))
        ).apply {
            letter = "~"
            color = Color(180, 150, 200, 220)  // Light purple
        }

        /** Convenience factory for randomize action */
        fun randomize(dist: ProbabilityDistribution = UniformRealDistribution(-1.0, 1.0)) = AdjustValueAction(
            amount = AdjustValueAmount.Random(dist)
        ).apply {
            letter = "R"
            color = Color(100, 200, 100, 220)  // Green
        }

        /** Convenience factory for increment action (add a value) */
        fun increment(v: Double = 0.1) = AdjustValueAction(
            amount = AdjustValueAmount.Value(v),
            operation = AdjustValueOperation.Add
        ).apply {
            letter = "+"
            color = Color(200, 200, 100, 220)  // Light yellow
        }

        /** Convenience factory for decrement action (subtract a value) */
        fun decrement(v: Double = 0.1) = AdjustValueAction(
            amount = AdjustValueAmount.Value(-v),
            operation = AdjustValueOperation.Add
        ).apply {
            letter = "-"
            color = Color(200, 100, 100, 220)  // Light red
        }

        /** Convenience factory for synapse strength action */
        fun synapseStrength(v: Double = 1.0) = AdjustValueAction(
            amount = AdjustValueAmount.Value(v),
            target = AdjustValueTarget.SynapseStrength
        ).apply {
            letter = "W"
            color = Color(255, 180, 100, 220)  // Orange
        }
    }
}

/**
 * Forces touched spiking neurons to spike by setting [Neuron.isSpike] to true.
 * Non-spiking neurons are ignored.
 */
class ForceSpikeAction : WandAction(), EditableObject {

    override val description: String get() = "Force spike"

    override var letter: String = "F"
    override var color: Color = NetworkPreferences.spikingColor

    override suspend fun apply(model: NetworkModel, networkPanel: NetworkPanel, undoState: MutableMap<Any, Any?>) {
        if (model !is Neuron || !model.updateRule.isSpikingRule) return
        val network = networkPanel.network
        undoState.putIfAbsent(model, with(network) { model.isSpike })
        with(network) { model.isSpike = true }
    }

    override fun endAction(networkPanel: NetworkPanel, undoState: Map<Any, Any?>) {
        if (undoState.isEmpty()) return
        val network = networkPanel.network

        @Suppress("UNCHECKED_CAST")
        val neuronDiffs = undoState.filterKeys { it is Neuron } as Map<Neuron, Boolean>
        if (neuronDiffs.isEmpty()) return

        val neuronRedos = neuronDiffs.keys.associateWith { with(network) { it.isSpike } }
        networkPanel.undoManager.addUndoableAction(
            description = undoDescription(neuronDiffs.size),
            undo = { neuronDiffs.forEach { (neuron, prev) -> with(network) { neuron.isSpike = prev } } },
            redo = { neuronRedos.forEach { (neuron, redo) -> with(network) { neuron.isSpike = redo } } }
        )
    }

    override fun copy(): CopyableObject = ForceSpikeAction().also {
        it.letter = letter
        it.color = color
        it.radius = radius
    }

    override val name: String get() = "Force spike"
}

/**
 * Creates synapses from currently selected neurons to the neurons the wand touches.
 * Uses a configurable connection strategy to determine which connections to make and how to initialize weights.
 */
class ConnectFromSourceAction(
    connectionStrategy: ConnectionStrategy = AllToAll()
) : WandAction(), EditableObject {

    /**
     * The connection strategy determines which synapses to create and how to initialize their weights.
     */
    var connectionStrategy by GuiEditable(
        initValue = connectionStrategy,
        label = "Connection strategy",
        description = "Strategy for creating connections from source neurons to touched neurons",
        order = 10
    )

    override val description: String get() = "Connect from selection (${connectionStrategy.name})"

    override var letter: String = "C"
    override var color: Color = Color(200, 100, 200, 220)  // Purple

    @Transient
    private val createdSynapses = mutableListOf<Synapse>()

    override fun beginAction(networkPanel: NetworkPanel) {
        createdSynapses.clear()
    }

    override suspend fun apply(model: NetworkModel, networkPanel: NetworkPanel, undoState: MutableMap<Any, Any?>) {
        if (model !is Neuron) return
        val sourceNeurons = networkPanel.selectionManager.filterSelectedSourceModels<Neuron>()
        val network = networkPanel.network

        // Use the connection strategy to create synapses from sources to this target
        val newSynapses = connectionStrategy.connectNeurons(sourceNeurons, listOf(model))

        // Filter and add synapses
        for (synapse in newSynapses) {
            // Skip self-connections (strategy may allow them but wand typically shouldn't)
            if (synapse.source == synapse.target) continue

            // The network turns down a synapse between neurons that are already connected
            if (network.addNetworkModelAsync(synapse) != null) createdSynapses.add(synapse)
        }
    }

    override fun endAction(networkPanel: NetworkPanel, undoState: Map<Any, Any?>) {
        if (createdSynapses.isNotEmpty()) {
            networkPanel.recordAddition(createdSynapses.toList(), "Wand: created ${createdSynapses.size} synapses")
        }
        createdSynapses.clear()
    }

    override fun undoDescription(count: Int): String = "Wand: connect from selection"

    override fun copy(): CopyableObject = ConnectFromSourceAction(connectionStrategy.copy()).also {
        it.letter = letter
        it.color = color
        it.radius = radius
    }

    override val name: String get() = "Connect from selection"
}

/**
 * Creates synapses from the touched neuron to neighboring neurons within a radius.
 * Uses a configurable connection strategy to determine which connections to make and how to initialize weights.
 */
class ConnectToNeighborsAction(
    connectionStrategy: ConnectionStrategy = AllToAll(),
    connectionRadius: Double = 100.0
) : WandAction(), EditableObject {

    /**
     * The connection strategy determines which synapses to create and how to initialize their weights.
     */
    var connectionStrategy by GuiEditable(
        initValue = connectionStrategy,
        label = "Connection strategy",
        description = "Strategy for creating connections to neighboring neurons",
        order = 10
    )

    /**
     * Radius within which to find target neurons for connection.
     */
    var connectionRadius by GuiEditable(
        initValue = connectionRadius,
        label = "Connection radius",
        description = "Radius within which to connect to neighboring neurons",
        min = 1.0,
        order = 20
    )

    override val description: String get() = "Connect to neighbors (r=${"%.0f".format(connectionRadius)})"

    override var letter: String = "N"
    override var color: Color = Color(100, 200, 200, 220)  // Cyan

    @Transient
    private val createdSynapses = mutableListOf<Synapse>()

    override fun beginAction(networkPanel: NetworkPanel) {
        createdSynapses.clear()
    }

    override suspend fun apply(model: NetworkModel, networkPanel: NetworkPanel, undoState: MutableMap<Any, Any?>) {
        if (model !is Neuron) return
        val network = networkPanel.network

        // Find all neurons within connectionRadius of the touched neuron
        val neighbors = model.getNeuronsInRadius(network.flatNeuronList, connectionRadius)

        // Use the connection strategy to create synapses from this neuron to neighbors
        val newSynapses = connectionStrategy.connectNeurons(listOf(model), neighbors)

        // Filter and add synapses
        for (synapse in newSynapses) {
            // Skip self-connections
            if (synapse.source == synapse.target) continue

            // The network turns down a synapse between neurons that are already connected
            if (network.addNetworkModelAsync(synapse) != null) createdSynapses.add(synapse)
        }
    }

    override fun endAction(networkPanel: NetworkPanel, undoState: Map<Any, Any?>) {
        if (createdSynapses.isNotEmpty()) {
            networkPanel.recordAddition(createdSynapses.toList(), "Wand: created ${createdSynapses.size} synapses to neighbors")
        }
        createdSynapses.clear()
    }

    override fun undoDescription(count: Int): String = "Wand: connect to neighbors"

    override fun copy(): CopyableObject = ConnectToNeighborsAction(connectionStrategy.copy(), connectionRadius).also {
        it.letter = letter
        it.color = color
        it.radius = radius
    }

    override val name: String get() = "Connect to neighbors"
}

/**
 * Prunes (deletes) synapses based on an absolute threshold.
 * Synapses are deleted immediately as the wand touches them.
 */
class PruneWeightsAction(
    threshold: Double = 0.5
) : WandAction(), EditableObject {

    var threshold by GuiEditable(
        initValue = threshold,
        label = "Threshold",
        description = "Remove synapses where |strength| < threshold",
        min = 0.0,
        order = 10
    )

    override val description: String
        get() = "Prune weights (|w| < ${"%.2f".format(threshold)})"

    override var letter: String = "P"
    override var color: Color = Color(200, 50, 50, 220)

    @Transient
    private val prunedSynapses = mutableListOf<Synapse>()

    override fun beginAction(networkPanel: NetworkPanel) {
        prunedSynapses.clear()
    }

    override suspend fun apply(model: NetworkModel, networkPanel: NetworkPanel, undoState: MutableMap<Any, Any?>) {
        if (model !is Synapse) return

        if (Math.abs(model.strength) < threshold) {
            prunedSynapses.add(model)
            model.delete()
        }
    }

    override fun endAction(networkPanel: NetworkPanel, undoState: Map<Any, Any?>) {
        if (prunedSynapses.isNotEmpty()) {
            val synapses = prunedSynapses.toList()
            val network = networkPanel.network
            // The network turns down a synapse whose neurons have been connected again since. It stays out
            var restored = emptyList<Synapse>()
            networkPanel.undoManager.addUndoableAction(
                description = "Wand: pruned ${synapses.size} synapses",
                undo = {
                    val accepted = synapses.mapNotNull { synapse ->
                        network.addNetworkModelAsync(synapse, usePlacementManager = false, useAutoAssignedId = false)
                            ?.let { synapse to it }
                    }
                    accepted.map { it.second }.awaitAll()
                    restored = accepted.map { it.first }
                    restored.forEach { it.afterRestore() }
                },
                redo = { restored.forEach { it.delete() } }
            )
            prunedSynapses.clear()
        }
    }

    override fun undoDescription(count: Int): String = "Wand: prune weights"

    override fun copy(): CopyableObject = PruneWeightsAction(threshold).also {
        it.letter = letter
        it.color = color
    }

    override val name: String get() = "Prune weights"
}
