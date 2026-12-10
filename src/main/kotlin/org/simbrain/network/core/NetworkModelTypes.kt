/**
 * The kinds of network model that are made by filling in a template: [networkModelTypes] names each one and says how
 * to get its template. The Insert menu of a network window and the `add` command of the command line are both built
 * from this list, so a kind of model added here gets a menu item, a creation dialog, and a command, with undo, and
 * the two stay the same.
 *
 * A template describes a model before it exists, as properties that a dialog shows and a command sets by name. What a
 * dialog would otherwise do after creating the model, such as laying out its neurons, belongs in the template's
 * [NetworkModelTemplate.create], where the command line gets it too.
 */
package org.simbrain.network.core

import org.simbrain.network.llm.LanguageModel
import org.simbrain.network.llm.TinyLanguageModel
import org.simbrain.network.smile.ClassifierNetwork
import org.simbrain.network.subnetworks.BPTTNetwork
import org.simbrain.network.subnetworks.BackpropNetwork
import org.simbrain.network.subnetworks.CompetitiveNetwork
import org.simbrain.network.subnetworks.ConvolutionalNeuralNetwork
import org.simbrain.network.subnetworks.FeedForward
import org.simbrain.network.subnetworks.Hopfield
import org.simbrain.network.subnetworks.RestrictedBoltzmannMachine
import org.simbrain.network.subnetworks.SOMNetwork
import org.simbrain.network.subnetworks.SRNNetwork
import org.simbrain.util.propertyeditor.EditableObject

/** What a new network model is to be like, as properties editable in a dialog and settable from the command line. */
interface NetworkModelTemplate : EditableObject {

    /**
     * Make the model described, for [network], without adding it. Nothing may be asked of the user here.
     *
     * @throws IllegalArgumentException if the properties do not describe a model that can be made, with a message
     * that can be shown to the user
     * @throws IllegalStateException if the model can't be made here and now, with such a message
     */
    fun create(network: Network): NetworkModel
}

/**
 * A kind of network model that is created from a template.
 *
 * @param typeName what the kind is called at the command line, one lowercase word
 * @param label what it is called in menus and dialogs, as it reads in the middle of a sentence
 * @param description what it is, with its article, as it reads after "Add"
 * @param isSubnetwork whether it is listed with the subnetworks
 * @param helpUrl a documentation page for it, if there is one
 * @param newTemplate a template holding the default properties
 */
class NetworkModelType(
    val typeName: String,
    val label: String,
    val description: String,
    val isSubnetwork: Boolean = false,
    val helpUrl: String? = null,
    val newTemplate: () -> NetworkModelTemplate
)

/** The kinds of model that can be created from a template, in the order they are listed in the Insert menu. */
val networkModelTypes: List<NetworkModelType> = listOf(
    NetworkModelType("collection", "neuron collection", "a neuron collection") { NeuronCollection.CreationTemplate() },
    NetworkModelType("array", "neuron array", "a neuron array") { NeuronArray.CreationTemplate() },
    NetworkModelType("tensor", "tensor layer", "a tensor (CNN layer)") { TensorLayer.CreationTemplate() },
    NetworkModelType("classifier", "classifier", "a classifier") { ClassifierNetwork.ClassifierCreator() },
    NetworkModelType("sequence", "activation sequence", "an activation sequence") { ActivationSequence.CreationTemplate() },
    NetworkModelType("languagemodel", "language model", "a language model (LFM2.5-230M)") { LanguageModel.CreationTemplate() },
    NetworkModelType(
        "tinylanguagemodel", "tiny language model", "a small trainable language model with an op-level teaching interior"
    ) { TinyLanguageModel.CreationTemplate() },
    NetworkModelType("backprop", "backprop network", "a backprop network", isSubnetwork = true) {
        BackpropNetwork.CreationTemplate()
    },
    NetworkModelType(
        "bptt", "BPTT (backprop through time)", "a BPTT (backprop through time) network", isSubnetwork = true
    ) { BPTTNetwork.BPTTCreator() },
    NetworkModelType(
        "competitive", "competitive network", "a competitive network", isSubnetwork = true,
        helpUrl = "https://docs.simbrain.net/docs/network/neurongroups/competitive.html"
    ) { CompetitiveNetwork.CompetitiveCreator() },
    NetworkModelType("cnn", "convolutional neural network", "a convolutional neural network", isSubnetwork = true) {
        ConvolutionalNeuralNetwork.CreationTemplate()
    },
    NetworkModelType("feedforward", "feed forward network", "a feed forward network", isSubnetwork = true) {
        FeedForward.CreationTemplate()
    },
    NetworkModelType(
        "hopfield", "Hopfield network", "a Hopfield network", isSubnetwork = true,
        helpUrl = "https://docs.simbrain.net/docs/network/subnetworks/hopfield.html"
    ) { Hopfield.HopfieldCreator() },
    NetworkModelType(
        "rbm", "restricted Boltzmann machine", "a restricted Boltzmann machine", isSubnetwork = true
    ) { RestrictedBoltzmannMachine.RBMCreator() },
    NetworkModelType(
        "som", "SOM network", "a SOM (self-organizing map) network", isSubnetwork = true,
        helpUrl = "https://docs.simbrain.net/docs/network/subnetworks/selfOrganizingMap.html"
    ) { SOMNetwork.SOMCreator() },
    NetworkModelType(
        "srn", "SRN (simple recurrent network)", "an SRN (simple recurrent network)", isSubnetwork = true
    ) { SRNNetwork.SRNCreator() }
)
