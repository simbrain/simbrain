package org.simbrain.custom_sims.simulations

import org.simbrain.custom_sims.*
import org.simbrain.network.subnetworks.CompetitiveNetwork
import org.simbrain.util.toGrayScaleImage

/**
 * Demo for studying Competitive networks with ImageWorld,
 */
val competitiveImageSim = newSim {

    // Basic setup
    workspace.clearWorkspace()

    val docViewer = addSidebarInfo(
        """
            # Introduction
            
            This is like [Competitive network (shapes)](<sim:Competitive network (shapes)>), but the simulation is made up of two windows, the Network window, and the Image World window. In the Network window, the input layer is arranged into a grid of neurons, and the competitive group is initialized with randomized weights. The Image World window is made of colored images that act as the patterns for this simulation’s input neurons to the mirror. 
            
            # Activities

            ## Activity: Train the network on the images
            
            - Select different image patterns using the buttons at the bottom of the Image World window
            - Each time an image is chosen and the network is iterated, the network trains a neuron to respond to the selected pattern
            - The images have overlapping pixels, making it challenging to train each competitive neuron to a different image
            - The image pattern that activates the output neuron most will be the label of this output neuron
            
            Over time, the output neurons improve their ability to classify the clusters in the input space. The objective is to train the network so that each input pattern triggers a distinct output neuron.
            
            ## Explore further
            
            Right-click the competitive group to access advanced parameters. Here are experiments to try:
            
            **Leaky Learning:** Enable `Use Leaky learning` (rate `0.01`). This helps prevent dead neurons when patterns are highly overlapping. Train one image repeatedly, then try others - leaky learning should give better results.
            
            **Alvarez-Squire Method:** Change `Update method` to `Alvarez-Squire` with `Decay percent` of `0.001`. Train all images, then iterate without selecting new images. Watch the weights gradually decay, modeling memory consolidation.
            
            **Normalization:** Try disabling `Normalize inputs`. Images with more active pixels will produce stronger responses, which may help or hurt separation depending on the images.
            
            **Activation Dynamics:** Enable `Use activation dynamics` and `Add noise` to see more realistic, variable neuron responses instead of fixed 0/1 activations.
            
            For detailed explanations, see the [Competitive network (simple)](<sim:Competitive network (simple)>) simulation documentation. 
        
        """.trimIndent()
    )

    val networkComponent = addNetworkComponent("Network")
    placeComponent(networkComponent,0, 8, 391, 675)
    val network = networkComponent.network

    // Competitive network
    val competitive = CompetitiveNetwork(100, 5)
    network.addNetworkModelAsync(competitive)
    competitive.inputLayer.setUpperBound(1.0)
    val inputs = competitive.inputLayer

    // Image world
    val component = addImageWorld("Image World")
    placeComponent(component,393, 10, 565, 675)
    val w = 10
    val h = 10
    val imageWorld = component.world.apply {

        resetImageAlbum(w, h)
        setCurrentPipeline("Threshold 10x10")
        imageAlbum.addImage(
            listOf(
                1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 1.0, 0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0,
                0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0,
                1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0,
                0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0,
                0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0,
                0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0, 1.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0
            ).toGrayScaleImage(w, h)
        )
        imageAlbum.addImage(
            listOf(
                1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0,
                0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0,
                0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 0.0, 1.0,
                1.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0,
                0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0,
                1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0
            ).toGrayScaleImage(w, h)
        )
        imageAlbum.addImage(
            listOf(
                1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0,
                0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0,
                0.0, 0.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 0.0, 0.0,
                0.0, 0.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 0.0, 0.0,
                0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0,
                0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0
            ).toGrayScaleImage(w, h)
        )
        imageAlbum.addImage(
            listOf(
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0,
                0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0,
                0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0,
                0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0,
                0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0
            ).toGrayScaleImage(w, h)
        )
        imageAlbum.addImage(
            listOf(
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0,
                0.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 0.0,
                0.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0,
                0.0, 1.0, 0.0, 1.0, 1.0, 1.0, 1.0, 0.0, 1.0, 0.0,
                0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0,
                0.0, 1.0, 0.0, 1.0, 0.0, 0.0, 1.0, 0.0, 1.0, 0.0,
                0.0, 1.0, 0.0, 1.0, 1.0, 1.0, 1.0, 0.0, 1.0, 0.0,
                0.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0,
                0.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0
            ).toGrayScaleImage(w, h)
        )
    }

    // Couple
    with(couplingManager) {
        createCoupling(
            imageWorld.imagePipelineCollection.currentPipeline.getProducer(imageWorld.imagePipelineCollection.currentPipeline::brightness),
            inputs.getConsumer(inputs::activationArray))
    }

}