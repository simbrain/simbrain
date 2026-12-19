/**
 * The convolutional neural network, a subnetwork around a pipeline of tensor layers and arrays, and what describes
 * one before it is made: [ConvolutionalNeuralNetwork.CreationTemplate], which builds the whole pipeline, and
 * [CnnPreset], the ready-made arrangements of layers it can start from.
 */
package org.simbrain.network.subnetworks

import kotlinx.coroutines.Dispatchers
import org.simbrain.network.core.*
import org.simbrain.network.trainers.CnnTrainerConfig
import org.simbrain.network.trainers.TrainingDataset
import org.simbrain.network.trainers.createSimpleTensorClassificationDataset
import org.simbrain.network.trainers.splitDataSet
import org.simbrain.util.UserParameter
import org.simbrain.util.copy
import org.simbrain.util.copyFrom
import org.simbrain.util.stats.ProbabilityDistribution

/**
 * A subnetwork wrapper around an existing CNN pipeline:
 * Tensor -> [Conv/Pool -> Tensor]* -> Flatten -> NeuronArray -> [WeightMatrix -> NeuronArray]*.
 *
 * Unlike a thin wrapper model, this subnetwork provides staged update semantics so one
 * [Network.update] iteration performs a full forward sweep through the CNN pipeline.
 */
class ConvolutionalNeuralNetwork(
    val inputTensorLayer: TensorLayer,
    val outputArray: NeuronArray,
) : Subnetwork() {

    val trainerConfig = CnnTrainerConfig()

    /** Ordered tensor connectors (conv/pool) discovered by walking from [inputTensorLayer]. */
    private val tensorConnectors: List<TensorConnector>

    /** Ordered tensor stages (output of each conv/pool connector). */
    private val tensorLayerStages: List<TensorLayer>

    /** The flatten connector bridging the last tensor to the first NeuronArray. */
    private val flattenConnector: FlattenConnector

    /** Ordered dense-layer weight matrices from flatten target to [outputArray]. */
    private val denseWeightMatrices: List<WeightMatrix>

    /** Ordered dense-layer NeuronArrays (targets of each weight matrix). */
    private val denseNeuronArrays: List<NeuronArray>

    /** All NeuronArrays in order: flatten target, then dense layers. */
    private val allNeuronArrays: List<NeuronArray>

    var trainingSet: TrainingDataset

    var testingSet: TrainingDataset

    init {
        val initialData = createSimpleTensorClassificationDataset(
            inputShape = inputTensorLayer.shape,
            nOutputs = outputArray.size
        )
        val (defaultTrainingSet, defaultTestingSet) = splitDataSet(initialData, 0.8)
        trainingSet = defaultTrainingSet
        testingSet = defaultTestingSet

        // Discover pipeline by walking the graph from inputTensor
        val connectors = mutableListOf<TensorConnector>()
        val stages = mutableListOf<TensorLayer>()
        var currentTensor = inputTensorLayer

        while (true) {
            val flattenOut = currentTensor.outgoingFlattenConnectors
            if (flattenOut.isNotEmpty()) {
                flattenConnector = flattenOut.first()
                break
            }
            val outgoing = currentTensor.outgoingTensorConnectors
            check(outgoing.isNotEmpty()) {
                "Pipeline broken: Tensor '${currentTensor.displayName}' has no outgoing connectors"
            }
            val connector = outgoing.first()
            connectors.add(connector)
            stages.add(connector.target)
            currentTensor = connector.target
        }
        tensorConnectors = connectors
        tensorLayerStages = stages

        // Walk WeightMatrix chain from flatten target to outputArray
        val wms = mutableListOf<WeightMatrix>()
        val nas = mutableListOf<NeuronArray>()
        var currentLayer: Layer = flattenConnector.target
        while (currentLayer != outputArray) {
            val wm = currentLayer.outgoingConnectors.filterIsInstance<WeightMatrix>().first()
            wms.add(wm)
            nas.add(wm.target as NeuronArray)
            currentLayer = wm.target as Layer
        }
        denseWeightMatrices = wms
        denseNeuronArrays = nas
        allNeuronArrays = ArrayList<NeuronArray>().apply {
            add(flattenConnector.target as NeuronArray)
            addAll(nas)
        }

        // Register all pipeline elements as children of this subnetwork.
        val pipelineComponents = ArrayList<NetworkModel>().apply {
            add(inputTensorLayer)
            addAll(tensorConnectors)
            addAll(tensorLayerStages)
            add(flattenConnector)
            add(flattenConnector.target)
            addAll(denseNeuronArrays)
            addAll(denseWeightMatrices)
        }.distinct()

        addModels(pipelineComponents)

        // If any pipeline component is removed, remove this wrapper as well.
        pipelineComponents.forEach { component ->
            component.events.deleted.on(Dispatchers.Default) {
                delete()
            }
        }
    }

    // Deleting any pipeline component asynchronously self-deletes the whole CNN (see the deleted-listener
    // in init), a cascade undo cannot reconstruct. So the entire pipeline is protected: it can only be
    // removed by deleting the whole subnetwork.
    override val protectedChildModels: List<NetworkModel> get() = modelList.all

    context(network: Network)
    override fun update() {
        // Forward through CNN tensor stages (TensorConnector.propagate + Tensor.update)
        for (i in tensorConnectors.indices) {
            tensorLayerStages[i].inputs.fill(0.0)
            tensorConnectors[i].propagate()
            tensorLayerStages[i].update()
        }

        // Flatten + dense layers: use standard Layer accumulate/update cycle.
        // NeuronArray.accumulateInputs() handles both WeightMatrix PSR and FlattenConnector propagation.
        for (na in allNeuronArrays) {
            na.accumulateInputs()
            na.update()
        }
    }

    override fun randomize(randomizer: ProbabilityDistribution?) {
        tensorConnectors.filterIsInstance<ConvolutionConnector>().forEach {
            it.heInitialize()
            it.clearGrads()
            it.events.updated.fire()
        }
        tensorLayerStages.forEach {
            it.biases.fill(0.0)
            it.clearGradients()
            it.events.updated.fire()
        }
        inputTensorLayer.clearGradients()
        denseWeightMatrices.forEach {
            config.weightInitializationStrategy.initializeWeights(it)
            it.events.updated.fire()
        }
        denseNeuronArrays.forEach {
            it.biases.fill(0.0)
            it.events.updated.fire()
        }
    }

    override fun copy(): ConvolutionalNeuralNetwork {
        // Deep-copy the entire pipeline: create new components with same structure.

        // Copy input tensor
        val newInput = TensorLayer(inputTensorLayer.shape).apply {
            System.arraycopy(inputTensorLayer.activations, 0, activations, 0, activations.size)
            System.arraycopy(inputTensorLayer.biases, 0, biases, 0, biases.size)
            copySettingsFrom(inputTensorLayer)
            label = inputTensorLayer.label
            location = inputTensorLayer.location
        }

        // Copy tensor stages and connectors
        var prevTensor = newInput
        for (i in tensorConnectors.indices) {
            val origTensor = tensorLayerStages[i]
            val newTensorLayer = TensorLayer(origTensor.shape).apply {
                System.arraycopy(origTensor.biases, 0, biases, 0, biases.size)
                copySettingsFrom(origTensor)
                label = origTensor.label
                location = origTensor.location
            }

            when (val origConn = tensorConnectors[i]) {
                is ConvolutionConnector -> {
                    ConvolutionConnector(prevTensor, newTensorLayer, origConn.kernelSize, origConn.numFilters, origConn.stride, origConn.padding).apply {
                        System.arraycopy(origConn.kernels, 0, kernels, 0, kernels.size)
                        System.arraycopy(origConn.filterBiases, 0, filterBiases, 0, filterBiases.size)
                        increment = origConn.increment
                        kernelGridMode = origConn.kernelGridMode
                    }
                }
                is PoolingConnector -> {
                    PoolingConnector(prevTensor, newTensorLayer, origConn.poolSize, origConn.stride, origConn.poolingType)
                }
            }
            prevTensor = newTensorLayer
        }

        // Copy flatten and dense chain
        val origFlatTarget = flattenConnector.target as NeuronArray
        val newFlatArray = NeuronArray(origFlatTarget.size).apply {
            label = origFlatTarget.label
            location = origFlatTarget.location
        }
        FlattenConnector(prevTensor, newFlatArray)

        var prevLayer: Layer = newFlatArray
        var newOutput: NeuronArray = newFlatArray
        for (i in denseWeightMatrices.indices) {
            val origNa = denseNeuronArrays[i]
            val newNa = NeuronArray(origNa.size).apply {
                updateRule = origNa.updateRule.copy()
                biases.copyFrom(origNa.biases)
                label = origNa.label
                location = origNa.location
            }
            WeightMatrix(prevLayer, newNa).apply {
                copyFrom(denseWeightMatrices[i])
            }
            prevLayer = newNa
            newOutput = newNa
        }

        return ConvolutionalNeuralNetwork(newInput, newOutput).apply {
            label = this@ConvolutionalNeuralNetwork.label
            trainingSet = this@ConvolutionalNeuralNetwork.trainingSet.copy()
            testingSet = this@ConvolutionalNeuralNetwork.testingSet.copy()
            trainerConfig.learningRate = this@ConvolutionalNeuralNetwork.trainerConfig.learningRate
            trainerConfig.beta1 = this@ConvolutionalNeuralNetwork.trainerConfig.beta1
            trainerConfig.beta2 = this@ConvolutionalNeuralNetwork.trainerConfig.beta2
            trainerConfig.batchSize = this@ConvolutionalNeuralNetwork.trainerConfig.batchSize
            trainerConfig.lossFunction = this@ConvolutionalNeuralNetwork.trainerConfig.lossFunction
            trainerConfig.computeAccuracy = this@ConvolutionalNeuralNetwork.trainerConfig.computeAccuracy
            trainerConfig.showEffectiveStepSize = this@ConvolutionalNeuralNetwork.trainerConfig.showEffectiveStepSize
            trainerConfig.weightInitializationStrategy = this@ConvolutionalNeuralNetwork.trainerConfig.weightInitializationStrategy.copy()
            trainerConfig.testConfiguration = this@ConvolutionalNeuralNetwork.trainerConfig.testConfiguration.copy()
            trainerConfig.stoppingCondition = this@ConvolutionalNeuralNetwork.trainerConfig.stoppingCondition.copy()
        }
    }

    private val config get() = trainerConfig

    /**
     * Describes a convolutional neural network to create, pipeline and all: an input tensor layer, conv and pool
     * layers, a flatten layer, dense layers, and an output array.
     */
    class CreationTemplate : NetworkModelTemplate {

        @UserParameter(
            label = "Preset",
            description = "A ready-made arrangement of layers. Choosing one replaces the layers there were.",
            order = 10
        )
        var preset = CnnPreset.SMALL
            set(value) {
                field = value
                tensorLayers = value.tensorLayers()
                denseLayers = value.denseLayers
            }

        @UserParameter(label = "Height", description = "Height of the input", minimumValue = 1.0, order = 20)
        var height = 28

        @UserParameter(label = "Width", description = "Width of the input", minimumValue = 1.0, order = 30)
        var width = 28

        @UserParameter(label = "Channels", description = "Number of channels of the input", minimumValue = 1.0, order = 40)
        var channels = 1

        @UserParameter(label = "Outputs", description = "Number of output neurons", minimumValue = 1.0, order = 50)
        var outputs = 10

        /**
         * The conv and pool layers, from the input on. A dialog sets them one by one; where there is only text to
         * go by, as at the command line, they are those of [preset].
         */
        var tensorLayers: List<AttachedModelTemplate<TensorLayer>> = preset.tensorLayers()

        /** The number of neurons in each dense layer between the flatten layer and the output. */
        var denseLayers: List<Int> = preset.denseLayers

        override fun create(network: Network): ConvolutionalNeuralNetwork {
            require(height > 0 && width > 0 && channels > 0) {
                "The input needs a height, a width and a number of channels of 1 or more."
            }
            require(tensorLayers.isNotEmpty()) { "A convolutional neural network needs at least one conv or pool layer." }
            require(outputs > 0) { "The number of output neurons must be 1 or more." }
            denseLayers.forEachIndexed { index, size ->
                require(size > 0) { "Dense layer ${index + 1} needs 1 or more neurons." }
            }

            val location = network.placementManager.insertionLocation
            val input = TensorLayer(TensorShape(height, width, channels)).apply {
                label = "Input"
                isClamped = true
                setLocation(location.x, location.y)
            }
            // Each layer is made from the one before it, which also places it above that one
            var lastTensor = input
            tensorLayers.forEachIndexed { index, layer ->
                val stage = try {
                    layer.create(lastTensor).first() as TensorLayer
                } catch (e: IllegalArgumentException) {
                    throw IllegalArgumentException("Tensor layer ${index + 1} can't be made: ${e.message}")
                }
                stage.label = (if (layer is PoolLayerTemplate) "Pool" else "Conv") + (index + 1)
                lastTensor = stage
            }
            var lastArray = (FlattenLayerTemplate().create(lastTensor).first() as NeuronArray).apply { label = "Flatten" }
            val arrays = denseLayers.mapIndexed { index, size -> "Dense${index + 1}" to size } + ("Output" to outputs)
            for ((label, size) in arrays) {
                val array = NeuronArray.CreationTemplate().apply { numNodes = size }.create(lastArray).first() as NeuronArray
                array.label = label
                lastArray = array
            }
            // Create the CNN wrapper — it discovers the pipeline from the input layer to the output array, through
            // the connectors hooked to each layer. Only the CNN subnetwork is added to the network; its children
            // live in the subnetwork's modelList and are removed from top-level networkModels.
            return ConvolutionalNeuralNetwork(input, lastArray)
        }
    }
}

/**
 * A ready-made arrangement of the layers of a convolutional neural network.
 */
enum class CnnPreset(private val label: String) {

    SMALL("Small") {
        override fun tensorLayers() = listOf(
            ConvLayerTemplate().apply { numFilters = 8 },
            PoolLayerTemplate(),
            ConvLayerTemplate().apply { numFilters = 16 },
            PoolLayerTemplate()
        )

        override val denseLayers = emptyList<Int>()
    },

    /** The layers of LeNet-5, with padding in the first layer so that it takes a 28 by 28 input. */
    LENET("LeNet") {
        override fun tensorLayers() = listOf(
            ConvLayerTemplate().apply { numFilters = 6; kernelSize = 5; activation = TensorActivation.TANH },
            PoolLayerTemplate().apply { poolingType = PoolingType.AVERAGE },
            ConvLayerTemplate().apply {
                numFilters = 16; kernelSize = 5; padding = Padding.VALID; activation = TensorActivation.TANH
            },
            PoolLayerTemplate().apply { poolingType = PoolingType.AVERAGE }
        )

        override val denseLayers = listOf(120, 84)
    };

    /** The conv and pool layers, as new templates each time, since whoever asks may go on to edit them. */
    abstract fun tensorLayers(): List<AttachedModelTemplate<TensorLayer>>

    /** The number of neurons in each dense layer. */
    abstract val denseLayers: List<Int>

    override fun toString() = label
}
