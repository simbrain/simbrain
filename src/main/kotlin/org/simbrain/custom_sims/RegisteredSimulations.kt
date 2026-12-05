/** Registers the simulations exposed through the simulation menu and command-line runner. */
package org.simbrain.custom_sims

import org.simbrain.custom_sims.simulations.*
import org.simbrain.custom_sims.simulations.backprop.cnnMNIST
import org.simbrain.custom_sims.simulations.behaviorism.classicalConditioning
import org.simbrain.custom_sims.simulations.behaviorism.operantWithEnvironment
import org.simbrain.custom_sims.simulations.behaviorism.simpleOperant
import org.simbrain.custom_sims.simulations.braitenberg.avoider
import org.simbrain.custom_sims.simulations.braitenberg.braitenbergGame
import org.simbrain.custom_sims.simulations.braitenberg.braitenbergSim
import org.simbrain.custom_sims.simulations.braitenberg.pursuer
import org.simbrain.custom_sims.simulations.cogsci.landmarkCognitiveMap
import org.simbrain.custom_sims.simulations.feature_demos.couplings.arrayTransforms
import org.simbrain.custom_sims.simulations.feature_demos.couplings.coupledVehicle
import org.simbrain.custom_sims.simulations.feature_demos.couplings.populationPlot
import org.simbrain.custom_sims.simulations.feature_demos.couplings.scalarTransforms
import org.simbrain.custom_sims.simulations.feature_demos.imageworld.imagePipelines
import org.simbrain.custom_sims.simulations.feature_demos.imageworld.imagesInAndOut
import org.simbrain.custom_sims.simulations.feature_demos.network.connectionPatterns
import org.simbrain.custom_sims.simulations.feature_demos.network.spikeResponderSim
import org.simbrain.custom_sims.simulations.feature_demos.network.spikeResponderSimArray
import org.simbrain.custom_sims.simulations.feature_demos.odorworld.npcBehaviors
import org.simbrain.custom_sims.simulations.feature_demos.speechsynthesizer.synthesizerDemo
import org.simbrain.custom_sims.simulations.demos.*
import org.simbrain.custom_sims.simulations.dynamical_systems.logisticMap
import org.simbrain.custom_sims.simulations.dynamical_systems.lorenzSystem
import org.simbrain.custom_sims.simulations.dynamical_systems.lorenzSystemSimbrain
import org.simbrain.custom_sims.simulations.dynamical_systems.recurrentNetArrayBased
import org.simbrain.custom_sims.simulations.dynamical_systems.recurrentProjection
import org.simbrain.custom_sims.simulations.dynamical_systems.twoNeuronDynamics
import org.simbrain.custom_sims.simulations.edge_of_chaos.edgeOfChaos
import org.simbrain.custom_sims.simulations.edge_of_chaos.edgeOfChaosBitStream
import org.simbrain.custom_sims.simulations.iac.*
import org.simbrain.custom_sims.simulations.imageworld.attentionAsGain
import org.simbrain.custom_sims.simulations.imageworld.cnnObjectDetector
import org.simbrain.custom_sims.simulations.leabra.*
import org.simbrain.custom_sims.simulations.ml.decisionBoundaries
import org.simbrain.custom_sims.simulations.ml.modelComparison
import org.simbrain.custom_sims.simulations.nettalk.nettalkComponentSim
import org.simbrain.custom_sims.simulations.neuroscience.*
import org.simbrain.custom_sims.simulations.nlp.contextualWordMeaningSim
import org.simbrain.custom_sims.simulations.nlp.lfm2LanguageModel
import org.simbrain.custom_sims.simulations.nlp.tinyLanguageModelSim
import org.simbrain.custom_sims.simulations.patterns_of_activity.cogMap3Objects
import org.simbrain.custom_sims.simulations.psychology.*
import org.simbrain.custom_sims.simulations.reading.triangleReadingSim
import org.simbrain.custom_sims.simulations.rl.braitenbergRL
import org.simbrain.custom_sims.simulations.rl.braitenbergRLPrograms
import org.simbrain.util.StructureDir
import org.simbrain.util.dir

/**
 * Use this DSL to create the structure of the simulation menu in the Simbrain Desktop.
 *
 * `dir` is a JMenu
 * `item` is a JMenuItem.
 *
 * Note that items in a dir appear in the order given unless `alphabetical` is set to true. See [StructureDir].
 *
 * The label given is used both as the Menu Item name, and in the command line as the name to
 * use to call them using "run sim" (see build.gradle#runSim). If duplicate labels are used the first one encountered
 * will be run from the command line.
 */
val simulations = dir("Simulations", alphabetical = true ) {

    // dir("Hebbian") {
    //     item("1. Basic Hebb") { hebbianAssociatorSimple }
    //     item("2. Feed forward associator") { hebbianFeedForward }
    //     item("3. Recurrent Hebb") { hebbianAssociator }
    // }

    dir("Backprop") {
        item("XOR") { xorSim }
        item("Three object detector") { threeObjectDetector }
        item("Cars dataset") { mtcarsRegression }
        item("Three layer auto-encoder") { backpropAutoEncoder }
        item("Feed-forward MNIST") { tinyMNIST }
        item("CNN MNIST") { cnnMNIST }
        item("Remember one symbol (BPTT)", beta = true) { bpttRememberSymbol }
        item("Pattern generator (BPTT)", beta = true) { bpttPatternGenerator }
    }

    dir("Braitenberg") {
        item("Pursuer") { pursuer }
        item("Avoider") { avoider }
        item("Braitenberg game") { braitenbergGame }
        item("Two Braitenberg vehicles") { braitenbergSim }
        item("Isopod simulation") { isopodSim }
    }

    dir("Reservoir networks") {
        item("Edge of chaos bit stream") { edgeOfChaosBitStream }
        item("Edge of chaos embodied") { edgeOfChaos }
        item("Binary reservoir") { binaryReservoir }
        // item("Pattern completion") { allostaticPatternCompletion }
        item("Object tracking reservoir") { objectTrackingSim }
    }

    dir("Psychology") {
        item("Botvinick-Plaut serial recall (BPTT)") { botvinickPlautSerialRecall }
        item("Burgess-Hitch positional context memory", beta = true) { serialOrderContextMemory }
        // item("Categorical perception", beta = true) { categoricalPerception }
        item("Heat-cold illusion") { heatColdSim }
        item("Localist and distributed representations") { localistAndDistributedRepresentations }
        item("Mirror neurons") { mirrorLearning }
        item("Mouse and eye tracking") { spiveyNet }
        item("Temporal attention network", beta = true) { denisonNet }
    }

    dir("IAC networks") {
        item("Jets and Sharks") { iacJetsSharksFull }
        item("Jets and Sharks (5 people)") { iacJetsSharks5People }
        item("Games") { iacGames }
        item("Languages") { iacLanguages }
        item("Movies") { iacMovies }
        item("Novels") { iacNovels }
        item("SpongeBob") { iacSpongeBob }
    }

    dir("Behaviorism") {
        item("Simple operant") { simpleOperant }
        item("Classical conditioning") { classicalConditioning }
        item("Operant with environment") { operantWithEnvironment }
    }

    dir("Cognitive maps", alphabetical = true) {
        item("Landmark cognitive map", beta = true) { landmarkCognitiveMap }
        item("Agent trails") { kAgentTrails }
        item("Field image (sensors)") { fieldImageDemo }
        item("Field image (place cells)") { fieldImagePlaceCellsDemo }
        item("Three object recurrent") { cogMap3Objects }
    }

    dir("Language") {
        item("Basic word embeddings") { nlpSimBasic }
        item("Contextual embeddings (BERT)", beta = true) { contextualWordMeaningSim }
        item("NETtalk") { nettalkComponentSim }
        item("Triangle model of reading", beta = true) { triangleReadingSim }
        item("Next-word prediction (SRN)") { srnElmanSentences }
        //item("Tiny language model") { tinyLanguageModelFF }
        item("Tiny language model") { tinyLanguageModelSim }
        // The "(Beta)" prefix is deliberate (per Jeff): discoverable without the beta opt-in,
        // while still flagged as beta.
        item("(Beta) Pretrained language model (LFM2.5)") { lfm2LanguageModel }
    }

    dir("Neuroscience") {
        dir("Neurons") {
            item("Spiking neuron") { spikingNeuron }
            item("Spiking neurons two inputs") { spikingNeuronTwoInputs }
            item("Hodgkin-Huxley neuron") { hodgkinHuxleyNeuron }
        }
        dir("Synapses") {
            item("STDP") { stdpSim }
        }
        dir("Gap junctions") {
            item("Gap junction basics") { gapJunctionBasics }
            item("Coupled sheet (retina)") { coupledSheet }
            item("Traveling waves") { travelingWaves }
        }
        dir("Networks") {
            item("Spiking network") { spikingNetworkSimulation }
            item("E/I balance") { excitatoryInhibitoryBalance }
            item("Izhikevich network (1000 neurons)") { izhikevichNetwork }
            item("Izhikevich network (array)") { izhikevichNetworkArray }
            item("Cortical layers", beta = true) { corticalLayers }
            //item("Cortical areas") { cortexKuramoto }
        }
        item("Nematode simulation") { nematodeThermotaxis }
    }

    dir("Evolution") {
        // item("Evolve avoider") { evolveAvoider }
        // item("Evolve thirsty cows") { evolveCow }
        item("Evolve grazing cows") { grazingCows }
        item("Evolve mouse pursuer", beta = true) { evolveMousePursuer }
        // item("Evolve autoencoder") { evolveAutoAssociator }
        // item("Evolve modular (Clune et. al.)") { evolveModularity }
        item("Evolve network") { evolveNetwork }
        item("Evolve resource pursuer") { evolveResourcePursuer }
        // item("Evolve mouse (sandbox)") { evolveMouse }
        // item("Evolve XOR") { evolveXor }
        item("Evolve XOR") { evolveXor }
    }

    dir("Competitive") {
        item("Competitive network (simple)") { competitiveSim }
        item("Competitive network (shapes)") { competitiveGridSim }
        //item("Competitive image network") { competitiveImageSim }
        item("SOM network (animals)") { SOMSim }
        item("SOM network (smell)") { somNetSmells }
    }

    dir("Feature demos") {
        dir("Couplings") {
            item("Scalar transforms") { scalarTransforms }
            item("Array transforms") { arrayTransforms }
            item("Plotting a population") { populationPlot }
            item("Vehicle wired by couplings") { coupledVehicle }
        }
        dir("Image World") {
            item("Image pipelines") { imagePipelines }
            item("Images in and out") { imagesInAndOut }
        }
        dir("Network") {
            item("Connection patterns") { connectionPatterns }
            item("Spike responders") { spikeResponderSim }
            item("Spike responders (array)") { spikeResponderSimArray }
        }
        dir("Odor World") {
            item("NPC behaviors") { npcBehaviors }
        }
        dir("Speech synthesizer") {
            item("Synthesizer demo") { synthesizerDemo }
        }
    }

    dir("Dynamical systems") {
        item("Logistic map") { logisticMap }
        item("Two-neuron dynamics") { twoNeuronDynamics }
        item("Lorenz attractor") { lorenzSystem }
        item("Lorenz attractor (pure Simbrain)") { lorenzSystemSimbrain }
        item("Recurrent net") { recurrentProjection }
        item("Recurrent net (array)") { recurrentNetArrayBased }
    }

    dir("Leabra") {
        item("Point neuron", beta = true) { pointNeuronSim }
        item("Layer inhibition", beta = true) { leabraInhibition }
        item("Error-driven learning", beta = true) { errorDrivenLearning }
        item("Working memory (1 stripe)", beta = true) { workingMemoryOneStripe }
        item("Learned gating", beta = true) { learnedGating }
        item("1-2-AX", beta = true) { oneTwoAx }
    }

    dir("Associative memory") {
        item("Hebbian associative memory") { autoAssociator }
        item("Hopfield patterns") { hopfieldPatterns }
        item("Discrete Hopfield") { discreteHopfieldSim }
        item("Continuous Hopfield") { hopfieldSimContinuous }
        item("Restricted Boltzmann machine") { rbmSim }
        item("Room schema") { roomSchemaSim }
        item("Modern Hopfield network (Beta)") { modernHopfieldSim }
    }

    dir("Machine learning") {
        item("Iris classifier") { irisClassifier }
        item("Decision boundaries") { decisionBoundaries }
        item("Model comparison") { modelComparison }
    }


    dir("Reinforcement learning") {
        item("Actor critic") { actorCritic }
        item("Braitenberg RL") { braitenbergRL }
        item("Braitenberg program learning", beta = true) { braitenbergRLPrograms }
    }

    dir("Vision") {
        item("Simple drawings (10 x 10)") { simpleImageWorld }
        //item("Photo album (100 x 100)") { photoAlbumExample }
        //item("3D view example") { view3dDemo }
        item("3D object recognition") { objectRecognition3D }
        item("3D navigation and lateral inhibition") { view3dNavigationLateralInhibitionDemo }
        item("Attention as gain", beta = true) { attentionAsGain }
        //item("CNN demo") { cnnDemo } // Develop into 3d demo
        item("CNN simple demo") { cnnSimpleLineDetector }
        item("CNN object recognition (100 x 100)") { cnnObjectDetector }
    }

}

/**
 * Called by build.gradle#runSim when invoking a headless simulation from the command line.
 */
suspend fun main(args: Array<String>) {

    if (args.isEmpty()) throw IllegalArgumentException(
        "Please supply a simulation name or an index. A list of possible values are:\n" +
                simulations.items.mapIndexed { index, (name, _) ->
                    "\t$index. $name"
                }.joinToString("\n")
    )

    val (_, sim) = try {
        val index = args[0].toInt()
        simulations.items.drop(index).first()
    } catch (e: NumberFormatException) {
        val name = args[0]
        simulations.items
            .firstOrNull { (key, _) -> key == name } ?: throw IllegalArgumentException(
            "Simulation $name not found. A list of possible values are:\n" +
                    simulations.items.mapIndexed { index, (name, _) -> "\t$index. $name" }.joinToString("\n")
        )
    } catch (e: NoSuchElementException) {
        throw IllegalArgumentException("Index is out of bound")
    }
    sim.run(optionString = if(args.size > 1) args[1] else null)
}
