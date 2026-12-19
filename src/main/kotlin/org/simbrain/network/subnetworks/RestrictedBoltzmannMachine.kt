package org.simbrain.network.subnetworks

import org.simbrain.network.core.*
import org.simbrain.network.trainers.UnsupervisedNetwork
import org.simbrain.network.trainers.UnsupervisedTrainer
import org.simbrain.network.trainers.updateBiases
import org.simbrain.network.updaterules.SigmoidalRule
import org.simbrain.network.util.Alignment
import org.simbrain.network.util.Direction
import org.simbrain.network.util.alignNetworkModels
import org.simbrain.network.util.offsetNetworkModel
import org.simbrain.util.*
import org.simbrain.util.math.SigmoidFunctions
import org.simbrain.util.stats.ProbabilityDistribution
import org.simbrain.util.stats.distributions.NormalDistribution
import org.simbrain.util.stats.distributions.TwoValued
import smile.math.matrix.Matrix

/**
 * RestrictedBoltzmannMachine implements restricted a Boltzman Machine
 *
 * See https://www.cs.toronto.edu/~hinton/absps/guideTR.pdf
 *
 * @author Makenzy Gilbert
 * @author Jeff Yoshimi
 */
class RestrictedBoltzmannMachine : Subnetwork, UnsupervisedNetwork {

    lateinit var hiddenLayer: NeuronArray

    lateinit var visibleLayer: NeuronArray

    @UserParameter(
        label = "Learning rate",
        description = "Step size for contrastive divergence updates. Controls how quickly weights adapt to input patterns.",
        order = 20,
    )
    var learningRate = .01

    @UserParameter(
        label = "RBM weight randomizer",
        showDetails = false,
        description = "Randomizer for RBM weights.",
        order = 30,
    )
    var rbmWeightRandomizer = NormalDistribution(0.0, .1)

    @UserParameter(
        label = "RBM bias randomizer",
        showDetails = false,
        description = "Randomizer for RBM biases.",
        order = 40,
    )
    var rbmBiasRandomizer = NormalDistribution(0.0, .01)

    val defaultRowsInputData = 10

    override lateinit var trainingData: MutableList<MutableList<Double>>

    override var testingData: MutableList<MutableList<Double>> = mutableListOf()

    override val inputLayer: NeuronArray
        get() = visibleLayer

    lateinit var visibleToHidden: WeightMatrix

    override lateinit var customInfo: InfoText

    override val trainer = UnsupervisedTrainer()

    constructor(numVisibleNodes: Int, numHiddenNodes: Int): super() {
        trainingData = mutableListOf()
        
        visibleLayer = NeuronArray(numVisibleNodes).apply {
            label = "Visible layer"
            gridMode = true
            isShowBias = false
            updateRule = SigmoidalRule()
        }
        this.addModel(visibleLayer)

        // Something like a softmax may be used? See 13.1
        hiddenLayer = NeuronArray(numHiddenNodes).apply {
            label = "Hidden layer"
            gridMode = true
            isShowBias = false
            updateRule = SigmoidalRule()
        }
        this.addModel(hiddenLayer)

        visibleToHidden = WeightMatrix(visibleLayer, hiddenLayer)
        this.addModel(visibleToHidden)
        alignNetworkModels(visibleLayer, hiddenLayer, Alignment.HORIZONTAL)
        offsetNetworkModel(visibleLayer, hiddenLayer, Direction.EAST, 200.0, 258.0, 126.0)

        randomize()

        customInfo = InfoText(stateInfoText)
    }

    @XStreamConstructor()
    constructor(): super()


    // See eq 1 https://www.cs.toronto.edu/~hinton/absps/guideTR.pdf
    val stateInfoText: String
        get() {
            val visE = (visibleLayer.activations * visibleLayer.biases).sum()
            val hidE = (hiddenLayer.activations * hiddenLayer.biases).sum()
            val wtsE = hiddenLayer.activations.mm(visibleLayer.activations.transpose()).mul(visibleToHidden.weights).sum()
            return "Energy: ${(-visE - hidE - wtsE).roundToString(2)}"
        }

    fun updateStateInfoText() {
        customInfo.text = stateInfoText
        events.customInfoUpdated.fire()
    }

    context(network: Network) override fun accumulateInputs() {
        visibleLayer.accumulateInputs()
    }

    context(network: Network)
    override fun update() {

        // "Positive phase": visible -> hidden
        hiddenLayer.accumulateInputs()
        hiddenLayer.update()
        updateWithSampling(hiddenLayer)

        // Negative phase: hidden -> visible "backwards" through weights
        // Note this is a "reconstructed visible" state, but for Simbrain we are setting the gui visible layer to the reconstructed values
        // Make the hidden layer a row vector and left multiply with the matrix, the make the result back into a column vector
        visibleLayer.addInputs(hiddenLayer.activations.transpose().mm(visibleToHidden.weights).transpose())
        visibleLayer.update()
        updateWithSampling(visibleLayer)

        updateStateInfoText()
    }

    context(network: Network)
    override fun trainOnInputData() {
        trainingData.forEach { row ->
            visibleLayer.activations = row.toDoubleArray().toColumnVector()
            trainOnCurrentPattern()
        }
    }

    context(network: Network)
    override fun trainOnCurrentPattern() {

        // "Positive phase"
        hiddenLayer.accumulateInputs()
        hiddenLayer.update()
        updateWithSampling(hiddenLayer)

        // Get "reconstructed" activations
        var reconstructedVisible = hiddenLayer.activations.transpose().mm(visibleToHidden.weights).transpose()
        reconstructedVisible += visibleLayer.biases
        updateWithSampling(reconstructedVisible)
        var reconstructedHidden = visibleToHidden.weights.mm(reconstructedVisible)
        reconstructedHidden += hiddenLayer.biases
        updateWithSampling(reconstructedHidden)

        // Positive gradient: hidden layer outer product visible layer
        val positiveGradient = hiddenLayer.activations.mm(visibleLayer.activations.transpose())
        // Negative gradient: same as positive but use reconstructions
        val negativeGradient = reconstructedHidden.mm(reconstructedVisible.transpose())

        //  Weight updates
        visibleToHidden.setMatrixValues(visibleToHidden.weights + (positiveGradient - negativeGradient) * learningRate)

        //  Bias updates.
        visibleLayer.updateBiases(visibleLayer.activations - reconstructedVisible, learningRate)
        hiddenLayer.updateBiases(hiddenLayer.activations - reconstructedHidden, learningRate)

        updateStateInfoText()

    }

    fun randomizeLayers(randomizer: ProbabilityDistribution? = null) {
        visibleLayer.randomize(randomizer ?: TwoValued(0.0, 1.0))
        hiddenLayer.randomize(randomizer ?: TwoValued(0.0, 1.0))
    }

    fun randomizeWeights(randomizer: ProbabilityDistribution? = null) {
        visibleToHidden.randomize(randomizer ?: rbmWeightRandomizer)
        visibleLayer.randomizeBiases(randomizer ?: rbmBiasRandomizer)
        hiddenLayer.randomizeBiases(randomizer ?: rbmBiasRandomizer)
    }

    override fun randomize(randomizer: ProbabilityDistribution?) {
        randomizeWeights(randomizer)
        randomizeLayers(randomizer)
    }

    override fun toString(): String {
        return """
            Name: $displayName
            Type: Restricted Boltzmann Machine
            Visible Layer: ${visibleLayer.size} units
            Hidden Layer: ${hiddenLayer.size} units
        """.trimIndent()
    }

    override fun copy(): RestrictedBoltzmannMachine {
        val copy = RestrictedBoltzmannMachine(visibleLayer.size, hiddenLayer.size)

        copy.visibleLayer.copyFrom(visibleLayer)
        copy.hiddenLayer.copyFrom(hiddenLayer)
        copy.visibleToHidden.copyFrom(visibleToHidden)
        copy.trainingData = trainingData.copy()
        copy.testingData = testingData.copy()
        copy.customInfo = InfoText(copy.stateInfoText)

        copy.learningRate = learningRate
        copy.trainer.copyFrom(trainer)

        return copy
    }



    /**
     * Helper class for creating new RBM's nets using [org.simbrain.util.propertyeditor.AnnotatedPropertyEditor].
     */
    class RBMCreator : NetworkModelTemplate {
        @UserParameter(label = "Number of visible inputs", order = 10)
        var numVisible: Int = 25

        @UserParameter(label = "Number of hidden units", order = 20)
        var numHidden: Int = 20

        fun create(): RestrictedBoltzmannMachine {
            return RestrictedBoltzmannMachine(numVisible, numHidden)
        }

        override fun create(network: Network) = create()

    }
}

/**
 * Apply logistic sigmoid to components, then treat the resulting values as probabilities and use those
 * probabilities to replace with 0 or 1.
 */
private fun updateWithSampling(array: Matrix) {
    array.validateColumnVector()
    (0 until array.nrow()).forEach { i ->
        array.set(i, 0, SigmoidFunctions.logistic(array.get(i, 0)))
        array.set(i, 0, if (Math.random() < array.get(i, 0)) 1.0 else 0.0)
    }
}

/**
 * Same as above but the NeuronArray is assumed to have been updated and sigmoidal which would apply the sigmoid.
 */
private fun updateWithSampling(na: NeuronArray) {
    na.activations.validateColumnVector()
    (0 until na.activations.nrow()).forEach{ i ->
        na.activations.set(i, 0, if (Math.random() < na.activations.get(i,0)) 1.0 else 0.0)
    }
}
