/**
 * The kinds of network model that are created starting from a model already in the network: a layer that a tensor
 * layer feeds, an array that an array feeds. [attachedModelTypes] lists them once, for the context menu of a node and
 * for `add <type> from=<model>` at the command line, as [networkModelTypes] does for the kinds that stand alone.
 */
package org.simbrain.network.core

import org.simbrain.util.UserParameter
import org.simbrain.util.propertyeditor.EditableObject
import kotlin.reflect.KClass
import kotlin.reflect.full.safeCast

/**
 * Describes models to make that start from a model of type [S]. The editable properties are what the user chooses.
 */
interface AttachedModelTemplate<S : NetworkModel> : EditableObject {

    /**
     * Make the models that start from [source] without adding them to the network: the new model, placed where it
     * goes beside the source, and then what connects the two. They are added in that order. Making the connection
     * hooks it to the source, so whoever does not go on to add the models has to delete them.
     *
     * @throws IllegalArgumentException if the settings can't be used with the source, with a message that can be
     * shown to the user
     */
    fun create(source: S): List<NetworkModel>
}

/**
 * A template together with the model it starts from.
 *
 * @param template what the user edits before [create] is called
 * @param create makes the models, as [AttachedModelTemplate.create] does
 */
class AttachedCreation(val template: EditableObject, val create: () -> List<NetworkModel>)

/**
 * A kind of model that is created starting from one already in the network.
 *
 * @param typeName the word for it at the command line, as one lowercase word
 * @param label what it is called in menus and dialogs, as it reads in the middle of a sentence
 * @param description what it is, with its article, as it reads after "Add"
 * @param sourceLabel what it starts from, with its article, as in "a tensor layer"
 * @param sourceType the kind of model it starts from
 * @param hasSettings false if there is nothing for the user to choose, so that no dialog is needed
 * @param newTemplate makes a template with the defaults for starting from the model given
 */
class AttachedModelType<S : NetworkModel>(
    val typeName: String,
    val label: String,
    val description: String,
    val sourceLabel: String,
    val sourceType: KClass<S>,
    val hasSettings: Boolean = true,
    val newTemplate: (S) -> AttachedModelTemplate<S>
) {

    /** What makes a model of this kind starting from [source], or null if it can't start from that. */
    fun startingFrom(source: Any): AttachedCreation? {
        val typed = sourceType.safeCast(source) ?: return null
        val template = newTemplate(typed)
        return AttachedCreation(template) { template.create(typed) }
    }
}

val attachedModelTypes: List<AttachedModelType<*>> = listOf(
    AttachedModelType(
        "conv", "conv layer", "a convolution layer that a tensor layer feeds", "a tensor layer", TensorLayer::class
    ) { ConvLayerTemplate() },
    AttachedModelType(
        "pool", "pool layer", "a pooling layer that a tensor layer feeds", "a tensor layer", TensorLayer::class
    ) { PoolLayerTemplate() },
    AttachedModelType(
        "flatten", "flatten layer", "a neuron array that holds the values of a tensor layer in one row",
        "a tensor layer", TensorLayer::class, hasSettings = false
    ) { FlattenLayerTemplate() },
    AttachedModelType(
        "array", "outgoing neuron array", "a neuron array that a neuron array feeds through a weight matrix",
        "a neuron array", NeuronArray::class
    ) { source -> NeuronArray.CreationTemplate().apply { numNodes = (source.size / 2).coerceAtLeast(1) } }
)

private const val DISTANCE_FROM_SOURCE = 400

/**
 * Put this model where one that [source] feeds goes, above it, and keep the network from choosing a place for it
 * when it is added.
 */
internal fun LocatableModel.placeAfter(source: LocatableModel) {
    shouldBePlaced = false
    setLocation(source.locationX, source.locationY - DISTANCE_FROM_SOURCE)
}

/**
 * Make what connects a new model to the one it starts from. A connector hooks itself to both ends before it is
 * fully made, so if making it fails, [unhook] has to take it off the source again.
 */
internal inline fun <C : NetworkModel> connecting(unhook: () -> Unit, make: () -> C): C = try {
    make()
} catch (e: Throwable) {
    unhook()
    throw e
}

private const val TOO_LARGE = "A layer of that size is too large to make."

/**
 * Make a model and what connects it, reporting a size there is no room for as a setting that can't be used. Both
 * the model and its connector hold arrays whose sizes come from the settings.
 */
internal inline fun <T> sizedToFit(make: () -> T): T = try {
    make()
} catch (e: NegativeArraySizeException) {
    throw IllegalArgumentException(TOO_LARGE, e)
} catch (e: OutOfMemoryError) {
    throw IllegalArgumentException(TOO_LARGE, e)
}

/**
 * Refuse an array whose length, the product of [factors], is more than an array can have. Multiplied as whole
 * numbers of the usual size, such a product wraps around, sometimes to a length that looks usable.
 */
internal fun requireRoomFor(vararg factors: Int) {
    val count = factors.fold(1L) { product, factor -> if (product > Int.MAX_VALUE) product else product * factor }
    require(count <= Int.MAX_VALUE) { TOO_LARGE }
}

class ConvLayerTemplate : AttachedModelTemplate<TensorLayer> {
    @UserParameter(label = "Filter size", description = "Spatial size of each filter", minimumValue = 1.0, order = 1)
    var kernelSize = 3

    @UserParameter(label = "Num filters", description = "Number of output filters", minimumValue = 1.0, order = 2)
    var numFilters = 8

    @UserParameter(label = "Stride", description = "Convolution stride", minimumValue = 1.0, order = 3)
    var stride = 1

    @UserParameter(
        label = "Padding",
        description = "Valid keeps the filter inside the input with no padding, while Same pads the input so the filter can extend beyond the original edges.",
        order = 4
    )
    var padding = Padding.SAME

    @UserParameter(label = "Activation", description = "Activation function for output tensor", order = 5)
    var activation = TensorActivation.RELU

    override val name = "Convolution layer"

    override fun create(source: TensorLayer): List<NetworkModel> = sizedToFit {
        requireRoomFor(numFilters, source.shape.channels, kernelSize, kernelSize)
        val shape = source.shape.convOutputShape(kernelSize, stride, padding, numFilters)
        requireRoomFor(shape.height, shape.width, shape.channels)
        val target = TensorLayer(shape)
        target.activationFunction = activation
        target.placeAfter(source)
        val connector = connecting({ source.outgoingTensorConnectors.removeAll { it.target === target } }) {
            ConvolutionConnector(source, target, kernelSize, numFilters, stride, padding)
        }
        listOf(target, connector)
    }
}

class PoolLayerTemplate : AttachedModelTemplate<TensorLayer> {
    @UserParameter(label = "Pool size", description = "Spatial size of pooling window", minimumValue = 1.0, order = 1)
    var poolSize = 2

    @UserParameter(label = "Stride", description = "Pooling stride", minimumValue = 1.0, order = 2)
    var stride = 2

    @UserParameter(label = "Pooling type", description = "MAX or AVERAGE pooling", order = 3)
    var poolingType = PoolingType.MAX

    override val name = "Pooling layer"

    override fun create(source: TensorLayer): List<NetworkModel> = sizedToFit {
        val target = TensorLayer(source.shape.poolOutputShape(poolSize, stride))
        target.placeAfter(source)
        val connector = connecting({ source.outgoingTensorConnectors.removeAll { it.target === target } }) {
            PoolingConnector(source, target, poolSize, stride, poolingType)
        }
        listOf(target, connector)
    }
}

/** There is nothing to choose: the array has one node for each value of the tensor layer. */
class FlattenLayerTemplate : AttachedModelTemplate<TensorLayer> {

    override val name = "Flatten layer"

    override fun create(source: TensorLayer): List<NetworkModel> = sizedToFit {
        val target = NeuronArray(source.shape.size)
        target.placeAfter(source)
        val connector = connecting({ source.outgoingFlattenConnectors.removeAll { it.target === target } }) {
            FlattenConnector(source, target)
        }
        listOf(target, connector)
    }
}
