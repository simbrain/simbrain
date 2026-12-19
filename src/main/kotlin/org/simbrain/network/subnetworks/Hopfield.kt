/**
 * The discrete Hopfield network, and [Hopfield.HopfieldCreator], the template that the Insert menu and the command
 * line make one from. Laying out the neurons is part of creating the network, so it is done by the template rather
 * than by whatever asks for the network.
 */
package org.simbrain.network.subnetworks

import org.simbrain.network.core.*
import org.simbrain.network.layouts.GridLayout
import org.simbrain.network.layouts.Layout
import org.simbrain.network.trainers.UnsupervisedNetwork
import org.simbrain.network.trainers.UnsupervisedTrainer
import org.simbrain.network.updaterules.ThresholdRule
import org.simbrain.util.*
import org.simbrain.util.stats.ProbabilityDistribution
import org.simbrain.util.stats.distributions.NormalDistribution

/**
 * A discrete Hopfield network.
 */
class Hopfield : Subnetwork, UnsupervisedNetwork {

    lateinit var neuronGroup: NeuronCollection

    override val inputLayer
        get() = neuronGroup

    lateinit var weightMatrix: WeightMatrix

    override val trainer = UnsupervisedTrainer()

    override lateinit var trainingData: MutableList<MutableList<Double>>

    override var testingData: MutableList<MutableList<Double>> = mutableListOf()

    @UserParameter(label = "Update function", order = 10)
    var updateFunc = HopfieldUpdate.SYNC

    @UserParameter(label = "Learning rate", order = 20)
    var learningRate = 0.25

    @UserParameter(
        label = "Hopfield weight randomizer",
        showDetails = false,
        description = "Randomizer for Hopfield weights.",
        order = 30,
    )
    var hopfieldWeightRandomizer = NormalDistribution(0.0, .1)

    override lateinit var customInfo: InfoText

    constructor(numNeurons: Int): super() {

        this.trainingData = mutableListOf()

        // Create main neuron collection
        val binary = ThresholdRule().apply {
            threshold = 0.0
            setCeiling(1.0)
            setFloor(0.0)
        }
        neuronGroup = addNeuronCollection(List(numNeurons) { Neuron().apply { updateRule = binary.copy() } })
        neuronGroup.label = "Neurons"
        neuronGroup.location = point(0.0, 0.0)
        neuronGroup.setIncrement(1.0)

        // Connect the neurons together
        weightMatrix = WeightMatrix(neuronGroup, neuronGroup)
        weightMatrix.label = "weights"
        addModel(weightMatrix)

        // Symmetric randomization
        // randomize() TODO()

        // Create info text
        customInfo = InfoText(stateInfoText).apply {

        }
    }

    @XStreamConstructor
    constructor(): super()

    context(network: Network) override fun trainOnInputData() {
        trainingData.forEach { row ->
            neuronGroup.activationArray = row.toDoubleArray()
            trainOnCurrentPattern()
        }
    }

    override fun randomize(randomizer: ProbabilityDistribution?) {
        weightMatrix.weights.randomizeSymmetric(randomizer ?: hopfieldWeightRandomizer)
        weightMatrix.events.updated.fire()
    }

    context(network: Network)
    override fun accumulateInputs() {
        neuronGroup.accumulateInputs()
    }

    context(network: Network)
    override fun update() {
        updateFunc.update(this)
        updateStateInfoText()
    }

    val stateInfoText: String
        get() = "Energy: " + getEnergy().format(2)

    fun getEnergy(): Double {
        // Convert activations to bipolar (-1, +1) for proper Hopfield energy calculation
        val bipolarActivations = neuronGroup.activations.applyFunction(::bipolar)
        return bipolarActivations.transpose()
            .mm(weightMatrix.weights)
            .mm(bipolarActivations)
            .mul(-.5)[0]
    }
    fun updateStateInfoText() {
        customInfo.text = stateInfoText
        events.customInfoUpdated.fire()
    }

    context(network: Network)
    override fun trainOnCurrentPattern() {
        weightMatrix.setMatrixValues(
            neuronGroup.activations
                .applyFunction(::bipolar)
                .mm(neuronGroup.activations.applyFunction(::bipolar).transpose())
                .mul(learningRate)
                .add(weightMatrix.weights)
        )
        weightMatrix.weights.zeroDiagonalInPlace()
        weightMatrix.events.updated.fire()
        events.updated.fire()
    }


    override fun toString(): String {
        return """
            Name: $displayName
            Type: Hopfield Network
            Neurons: ${neuronGroup.size}
        """.trimIndent()
    }

    override fun copy(): Hopfield {
        val copy = Hopfield()

        // Copy neuron collection and its properties
        copy.neuronGroup = copy.addNeuronCollection(neuronGroup.neuronList.map(Neuron::copy))

        // Copy weight matrix
        copy.weightMatrix = WeightMatrix(copy.neuronGroup, copy.neuronGroup)
        copy.weightMatrix.label = weightMatrix.label
        copy.weightMatrix.setMatrixValues(weightMatrix.weights.clone())
        copy.addModel(copy.weightMatrix)

        // Copy other properties
        copy.updateFunc = updateFunc
        copy.learningRate = learningRate
        copy.trainingData = trainingData.copy()
        copy.testingData = testingData.copy()

        // Copy custom info
        copy.customInfo = InfoText(stateInfoText)

        return copy
    }

    /**
     * Main forms of Hopfield update rule.
     */
    enum class HopfieldUpdate {
        STOCHASTIC {
            /**
             * Update a single randomly chosen neuron
             */
            context(network: Network)
            override fun update(hop: Hopfield) {
                val randomIndex = (0 until hop.neuronGroup.size).random()
                hop.neuronGroup.neuronList[randomIndex].activation = hop.weightMatrix.weights
                    .row(randomIndex)
                    .dot(hop.neuronGroup.activationArray.applyFunctionInPlace(::bipolar))
                    .let { binary(it) }
            }

            override fun toString(): String {
                return "Stochastic"
            }
        },
        SEQ {
            /**
             * Sequential update of neurons (same sequence every time)
             */
            context(network: Network)
            override fun update(hop: Hopfield) {
                (0 until hop.neuronGroup.size).forEach {
                    hop.neuronGroup.neuronList[it].activation = hop.weightMatrix.weights
                        .row(it)
                        .dot(hop.neuronGroup.activationArray.applyFunctionInPlace(::bipolar))
                        .let { binary(it) }
                }
            }


            override fun toString(): String {
                return "Sequential"
            }
        },
        SYNC {
            context(network: Network)
            override fun update(hop: Hopfield) {
                hop.neuronGroup.setActivations(
                    hop.weightMatrix.weights
                        .mm(hop.neuronGroup.activations.applyFunctionInPlace(::bipolar))
                        .applyFunction(::binary)
                        .toDoubleArray()
                )
            }

            override fun toString(): String {
                return "Synchronous"
            }
        };

        context(network: Network)
        abstract fun update(hop: Hopfield)
    }

    /**
     * Helper class for creating new Hopfield nets using [org.simbrain.util.propertyeditor.AnnotatedPropertyEditor].
     * It is also what the command line fills in to add one.
     */
    class HopfieldCreator : NetworkModelTemplate {

        /**
         * Default number of neurons.
         */
        val DEFAULT_NUM_UNITS: Int = 36

        @UserParameter(
            label = "Number of neurons",
            description = "How many neurons this Hofield net should have",
            order = -1
        )
        var numNeurons: Int = DEFAULT_NUM_UNITS

        @UserParameter(label = "Layout", description = "How the neurons are arranged", order = 10)
        var layout: Layout = GridLayout()

        fun create(): Hopfield {
            val hopfield = Hopfield(numNeurons)
            if (hopfield.neuronGroup.size == 2) {
                // A pair is set side by side, whatever the layout
                val (first, second) = hopfield.neuronGroup.neuronList
                second.setLocation(first.x + 100, first.y)
            } else {
                hopfield.neuronGroup.layout = layout
                hopfield.neuronGroup.applyLayout()
            }
            return hopfield
        }

        override fun create(network: Network) = create()
    }

}