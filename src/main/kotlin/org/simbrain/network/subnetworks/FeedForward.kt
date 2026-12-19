/**
 * The feed-forward network, and what describes one before it is made: [LayerList], the size and type of each layer,
 * and [LayeredNetworkTemplate], the template that the Insert menu and the command line fill in. The Backprop network
 * is created from the same description.
 */
package org.simbrain.network.subnetworks

import org.simbrain.network.core.Network
import org.simbrain.network.core.NetworkModelTemplate
import org.simbrain.network.core.NeuronArray
import org.simbrain.network.core.WeightMatrix
import org.simbrain.network.core.randomizeBiases
import org.simbrain.network.updaterules.LinearRule
import org.simbrain.network.updaterules.NeuronUpdateRule
import org.simbrain.network.updaterules.SigmoidalRule
import org.simbrain.network.util.Direction
import org.simbrain.network.util.MatrixDataHolder
import org.simbrain.network.util.ScalarDataHolder
import org.simbrain.network.util.offsetNetworkModel
import org.simbrain.util.UserParameter
import org.simbrain.util.propertyeditor.TextValue
import org.simbrain.util.stats.ProbabilityDistribution
import org.simbrain.util.stats.distributions.NormalDistribution
import java.awt.geom.Point2D

/**
 * A standard feed-forward network, as a succession of [NeuronArray] and [WeightMatrix] objects.
 *
 * @author Jeff Yoshimi
 */
open class FeedForward : Subnetwork {

    var betweenLayerInterval = 250

    /**
     * Ordered reference to [NeuronArray]'s maintained in [Subnetwork.modelList]
     */
    val layerList: MutableList<NeuronArray> = ArrayList()

    val wmList: MutableList<WeightMatrix> = ArrayList()

    lateinit var inputLayer: NeuronArray
        private set

    lateinit var outputLayer: NeuronArray
        private set

    constructor(): super()

    /**
     * @param nodesPerLayer Integers 1...n correspond to number of nodes in layers 1..n
     * @param initialPosition Center location for network.
     */
    constructor(nodesPerLayer: IntArray, initialPosition: Point2D?): super() {
        inputLayer = NeuronArray(nodesPerLayer[0])
        inputLayer.label = "Input"
        addModel(inputLayer)
        layerList.add(inputLayer)

        // Memory of last layer created
        var lastLayer = inputLayer

        // Make hidden layers and output layer
        for (i in 1 until nodesPerLayer.size) {
            val hiddenLayer = NeuronArray(nodesPerLayer[i])
            if (i < nodesPerLayer.size - 1) {
                val numHiddenLayers = nodesPerLayer.size - 2
                hiddenLayer.label = if (numHiddenLayers == 1) "Hidden" else "Hidden $i"
            } else {
                hiddenLayer.label = "Output"
            }
            addModel(hiddenLayer)
            layerList.add(hiddenLayer)
            offsetNetworkModel(
                lastLayer,
                hiddenLayer,
                Direction.NORTH,
                (betweenLayerInterval / 2).toDouble(),
                100.0,
                200.0
            )

            // Add weight matrix
            val wm = WeightMatrix(lastLayer, hiddenLayer)
            wm.randomize()
            addModel(wm)
            wmList.add(wm)

            // Reset last layer
            lastLayer = hiddenLayer
        }
        if (initialPosition != null) {
            setLocation(initialPosition.x, initialPosition.y)
        }
        outputLayer = lastLayer
    }

    override val name: String
        get() = "Feedforward"

    class CreationTemplate : LayeredNetworkTemplate() {
        override fun newNetwork(sizes: IntArray, location: Point2D) = FeedForward(sizes, location)
    }

    override fun onCommit() {}

    /**
     * A supplied [randomizer] applies to weights and biases alike; the differently scaled defaults are used
     * only when none is given. Passing one used to have no effect at all, which quietly made even a seeded
     * distribution produce a different network every time.
     */
    override fun randomize(randomizer: ProbabilityDistribution?) {
        wmList.forEach { wm -> wm.randomize(randomizer ?: NormalDistribution(0.0, .1)) }
        (layerList - inputLayer).forEach {
            it.clear()
            it.randomizeBiases(randomizer ?: NormalDistribution(0.0, .01))
        }
    }

    context(network: Network)
    override fun accumulateInputs() {
        inputLayer.accumulateInputs()
    }

    context(network: Network)
    override fun update() {
        inputLayer.update()
        for (i in 1 until layerList.size - 1) {
            layerList[i].accumulateInputs()
            layerList[i].update()
        }
        outputLayer.accumulateInputs()
        outputLayer.update()
    }

    fun hiddenLayers() = layerList.drop(1).take(layerList.size-2)

    override fun toString(): String {
        val hiddenLayerSizes = hiddenLayers().map { it.size }
        val hiddenInfo = if (hiddenLayerSizes.isEmpty()) "None" 
                        else hiddenLayerSizes.joinToString(", ")
        return """
            Name: $displayName
            Type: Feed Forward Network
            Input Layer: ${inputLayer.size} neurons
            Hidden Layers: $hiddenInfo
            Output Layer: ${outputLayer.size} neurons
            Total Layers: ${layerList.size}
        """.trimIndent()
    }

    override fun copy(): FeedForward {
        val copy = FeedForward()
        copy.betweenLayerInterval = betweenLayerInterval

        // Copy input layer
        copy.inputLayer = inputLayer.copy()
        copy.inputLayer.label = "Input"
        copy.addModel(copy.inputLayer)
        copy.layerList.add(copy.inputLayer)

        // Memory of last layer created
        var lastLayer = copy.inputLayer

        // Copy hidden layers and output layer
        for (i in 1 until layerList.size) {
            val layer = layerList[i].copy()
            if (i < layerList.size - 1) {
                val numHiddenLayers = layerList.size - 2
                layer.label = if (numHiddenLayers == 1) "Hidden" else "Hidden $i"
            } else {
                layer.label = "Output"
            }
            copy.addModel(layer)
            copy.layerList.add(layer)

            // Maintain layout
            offsetNetworkModel(
                lastLayer,
                layer,
                Direction.NORTH,
                (betweenLayerInterval / 2).toDouble(),
                100.0,
                200.0
            )

            // Copy weight matrix
            val wm = WeightMatrix(lastLayer, layer)
            wm.setMatrixValues(wmList[i-1].weights.clone())
            copy.addModel(wm)
            copy.wmList.add(wm)

            lastLayer = layer
        }

        copy.outputLayer = lastLayer
        return copy
    }
}

/**
 * What the neurons of a layer compute, among the kinds a layered network can be created with.
 *
 * @param newRule makes the update rule of a layer of this type. Each layer gets a rule of its own.
 */
enum class LayerType(
    private val label: String,
    val newRule: () -> NeuronUpdateRule<ScalarDataHolder, MatrixDataHolder>
) {
    LINEAR("Linear", { LinearRule() }),
    SIGMOID("Sigmoid", { SigmoidalRule() });

    override fun toString() = label

    companion object {

        /** @throws IllegalArgumentException if no type has the name given, ignoring case */
        fun named(name: String): LayerType = entries.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("Unknown layer type: $name. Options: $optionNames")

        /** The names a type can be given by, for a message. */
        val optionNames: String get() = entries.joinToString(", ") { it.name.lowercase() }
    }
}

data class LayerSpec(val size: Int, val type: LayerType) {
    override fun toString() = "$size:${type.name.lowercase()}"
}

/**
 * The layers of a layered network that is yet to be made, from input to output. As text it is the size of each layer
 * with its type, separated by commas, as in `4:linear,6:sigmoid,2:sigmoid`. A type left out, as in `4,6,2`, is the
 * usual one for the place of the layer: linear for the input layer and sigmoid for the others.
 */
data class LayerList(val layers: List<LayerSpec>) : TextValue {

    init {
        require(layers.size >= MIN_LAYERS) { "A layered network needs at least $MIN_LAYERS layers." }
        layers.forEach { require(it.size > 0) { "A layer needs at least one neuron." } }
    }

    val sizes: IntArray get() = layers.map { it.size }.toIntArray()

    override fun fromText(text: String) = LayerList(
        text.split(",").mapIndexed { index, part ->
            require(part.isNotBlank()) {
                "Layers are written with a comma between them and none left empty, as in 4,6:sigmoid,2."
            }
            val size = part.substringBefore(":").trim().toIntOrNull() ?: throw IllegalArgumentException(
                "A layer is written as its number of neurons, with a type if wanted, as in 6 or 6:sigmoid: $part"
            )
            val typeName = part.substringAfter(":", "")
            require(":" !in part || typeName.isNotBlank()) {
                "A layer type is missing after the colon in ${part.trim()}. Options: ${LayerType.optionNames}"
            }
            LayerSpec(size, if (":" in part) LayerType.named(typeName) else usualType(index))
        }
    )

    override fun toString() = layers.joinToString(",")

    companion object {

        const val MIN_LAYERS = 2

        /** The type a layer has unless another is chosen, by its place counting from the input layer at 0. */
        fun usualType(index: Int) = if (index == 0) LayerType.LINEAR else LayerType.SIGMOID

        /** Layers of the sizes given, from input to output, each of the usual type for its place. */
        fun ofSizes(vararg sizes: Int) = LayerList(sizes.mapIndexed { index, size -> LayerSpec(size, usualType(index)) })
    }
}

/**
 * Describes a layered network to create: a [FeedForward] network or one of its kinds, as [newNetwork] decides.
 */
abstract class LayeredNetworkTemplate : NetworkModelTemplate {

    @UserParameter(
        label = "Layers",
        description = "The number of neurons in each layer and its type, from input to output",
        order = 10
    )
    var layers = LayerList.ofSizes(5, 5, 5)

    protected abstract fun newNetwork(sizes: IntArray, location: Point2D): FeedForward

    override fun create(network: Network): FeedForward {
        val created = newNetwork(layers.sizes, network.placementManager.insertionLocation)
        created.layerList.zip(layers.layers).forEach { (layer, spec) -> layer.updateRule = spec.type.newRule() }
        return created
    }
}
