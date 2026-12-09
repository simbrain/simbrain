package org.simbrain.custom_sims.simulations

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import org.simbrain.custom_sims.*
import org.simbrain.network.core.*
import org.simbrain.network.layouts.LineLayout
import org.simbrain.util.*
import org.simbrain.util.projection.DataPoint
import org.simbrain.util.projection.HaloColoringManager
import org.simbrain.world.odorworld.OdorWorldDesktopComponent
import org.simbrain.world.odorworld.entities.EntityType
import org.simbrain.world.odorworld.sensors.SmellSensor
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import kotlin.math.sqrt

val kAgentTrails = newSim {

    val dispersion = 70.0
    val mouseLocation = point(120.0, 245.0)
    val cheeseLocation = point(120.0, 180.0)
    val flowerLocation = point(200.0, 100.0)
    val fishLocation = point(50.0, 100.0)

    workspace.clearWorkspace()

    val networkComponent = addNetworkComponent("Simple predictor")

//Sensory States + Predictions (861, 327, 441, 308)
//Simple Predictor (856, 0, 439, 296)
//empty.tmx (532, 248, 315, 388)
//Control Panel (533, 0, 151, 242)
//Information (0, 0, 516, 632)
//>

    addSidebarInfo(
    """
    # Agent Trails

    This simulation accompanies the paper _Narrowing the Explanatory Gap with Bridge Metaphors_ by Jeff Yoshimi. This is a simulation that consists of a network that is connected to an agent that exists in a 2D world (an odor world) where, when the action nodes are activated, the agent moves according to the neural activation. The agent's movement is traced as an agent trail in a PCA plot.

    # Simulation Details

    The prediction network predicts the next state of the sensory network based on the current activations of the sensory and motor neurons. Based on what the agent senses and how it moves, it predicts what it will sense next via a linear scaling function of the distance between the sensor and that object.

    The points on the plots are colored according to the predictions of the network, with the states that were predicted to occur next colored red with varying degrees of saturation. The red predicted next states move with the current point up to the end. After the agent has passed the 3 objects, its state in the predictor window can be called a bouquet of three arcs, each arc corresponding to one of the objects. After the agent has passed 5 excursions, it creates a spandrelled bouquet, mapping the flower and fish relative to the cheese. Each excursion is a different path that the agent can move on.

    After it has done 5 excursions, it correctly predicts the path that it will take. For example, after 5 excursions, it can correctly predict that it will take the mixed cheese/flower state based on what it senses in its sensory nodes and the actions it is taking.

    For a more theoretical application of this simulation, we recommend reading the paper that accompanies the simulation.

    # Activities

    ## Activity: Train the predictor on all paths

    In this simulation, the mouse is the agent with 3 objects: the cheese, fish, and flower. The mouse has 5 excursions it can take: to the cheese, to the fish, to the flower, to the cheese then flower,
    and to the cheese then fish. The sensory states and predictions show each excursion. The red corresponds to the path that the mouse is currently traveling, and the gray shows all the possible paths that
    the mouse can take. Below are the step-by-step instructions:

    1. Select an object from the `Control panel`, and the mouse will be activated and move towards the object you selected on the `Simple predictor` window.

        - For example, if the cheese-sensing neuron is on top of the cheese, then it is maximally activated.

        - As the agent moves away from the cheese, the neuron's activation diminishes to `0`.

    2. In the `Sensory states + predictions` window, the trail that the mouse walks is plotted in gray, and the predicted path of the mouse is red.

    3. Repeat this until all 5 paths are taken.

    4. After all 5 paths, Select any object again from the `Control panel`, and the predictor will be able to correctly predicts where the mouse travels.

    # References

    Yoshimi, J. (2014). [_Narrowing the Explanatory Gap with Bridge Metaphors_](https://www.cogsci.ucmercedlibrary.info/2014/ucm_cogsci_2014_3143-3148.pdf).

    # Credits

    Jasmine Lau

    [Jeff Yoshimi](https://jeffyoshimi.net/index.html)

    Kanly Thao
    """.trimIndent()
    )


    withGui {
        place(networkComponent) {
            location = point(SIM_WINDOW_GAP + 315 + SIM_WINDOW_GAP, SIM_WINDOW_GAP)
            width = 544
            height = 336
        }
    }

    val network = networkComponent.network

    val sensoryNet = network.addNeuronCollection(3).apply {
        label = "Sensory"
        location = point(-9.25, 95.93)
        neuronList.labels = listOf("Cheese", "Flower", "Fish")
        applyLayout(LineLayout(LABELED_NEURON_SPACING, LineLayout.LineOrientation.HORIZONTAL))
    }

    val actionNet = network.addNeuronCollection(3).apply {
        label = "Actions"
        location = point(0.0, -0.79)
        isClamped = true
        neuronList.labels = listOf("Straight", "Right", "Left")
        applyLayout(LineLayout(LABELED_NEURON_SPACING, LineLayout.LineOrientation.HORIZONTAL))
    }
    val (straightNeuron, rightNeuron, leftNeuron) = actionNet.neuronList

    val predictionNet = network.addNeuronCollection(3).apply {
        label = "Predicted"
        location = point(231.02, 24.74)
        applyLayout(LineLayout())
    }

    network.connectAllToAll(sensoryNet, predictionNet)
    network.connectAllToAll(actionNet, predictionNet)

    val errorNeuron = network.addNeuron {
        label = "Error"
        setLocation(268.0, 108.0)
    }

    var lastPredicted = predictionNet.neuronList.activations

    network.addUpdateAction(updateAction("Train prediction network") {
        val learningRate = 0.1

        val errors = (sensoryNet.neuronList.activations zip lastPredicted).map { (a, b) -> a - b }
        predictionNet.neuronList.auxValues = errors

        val sse = errors.map { it * it }.sum()
        errorNeuron.activation = sqrt(sse)

        network.flatSynapseList.forEach {
            it.strength = it.strength + learningRate * it.source.activation * it.target.auxValue
        }

        lastPredicted = predictionNet.neuronList.activations
    })

    val odorWorldComponent = addOdorWorldComponent("World")

    withGui {
        place(odorWorldComponent, SIM_WINDOW_GAP, SIM_WINDOW_GAP + 336 + SIM_WINDOW_GAP, 315, 388)
        // The objects and the mouse's paths fill only the upper left of the world, so show that region rather than
        // fitting the whole world into the small window
        val worldDesktop = getDesktopComponent(odorWorldComponent) as OdorWorldDesktopComponent
        withContext(Dispatchers.Swing) {
            (worldDesktop.parentFrame as? java.awt.Container)?.validate()
            worldDesktop.worldPanel.autoZoom = false
            worldDesktop.worldPanel.canvas.setViewBounds(Rectangle2D.Double(10.0, 15.0, 250.0, 250.0))
        }
    }

    val odorWorld = odorWorldComponent.world.apply {
        isObjectsBlockMovement = false
    }

    val mouse = odorWorld.addEntity(EntityType.Mouse).apply {
        location = mouseLocation
        heading = 90.0
        addDefaultEffectors()
        addSensor(SmellSensor())
        manualMovement.manualStraightMovementIncrement = 2.0
        manualMovement.manualMotionTurnIncrement = 2.0
    }

    val (straightMovement, turnLeft, turnRight) = mouse.effectors
    val (smellSensors) = mouse.sensors

    val cheese = odorWorld.addEntity(EntityType.Swiss).apply {
        location = cheeseLocation
        smellSource = SmellSource(doubleArrayOf(1.0, 0.0, 0.0)).apply {
            this.dispersion = dispersion
        }
    }

    val flower = odorWorld.addEntity(EntityType.Marigold).apply {
        location = flowerLocation
        smellSource = SmellSource(doubleArrayOf(0.0, 1.0, 0.0)).apply {
            this.dispersion = dispersion
        }
    }

    val fish = odorWorld.addEntity(EntityType.Fish).apply {
        location = fishLocation
        smellSource = SmellSource(doubleArrayOf(0.0, 0.0, 1.0)).apply {
            this.dispersion = dispersion
        }
    }

    odorWorld.update()

    with(couplingManager) {
        straightNeuron couple straightMovement
        leftNeuron couple turnLeft
        rightNeuron couple turnRight
        smellSensors couple sensoryNet
    }

    withGui {
        val plot = addProjectionPlot("Sensory states + predictions").apply {
            projector.tolerance = .001
        }
        place(plot) {
            location = point(SIM_WINDOW_GAP + 315 + SIM_WINDOW_GAP, SIM_WINDOW_GAP + 336 + SIM_WINDOW_GAP)
            width = 546
            height = 390
        }

        couplingManager.createCoupling(sensoryNet, plot)

        createControlPanel("Control panel", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {


            fun resetObjects() {
                cheese.location = cheeseLocation
                fish.location = fishLocation
                flower.location = flowerLocation
                mouse.location = mouseLocation
                cheese.heading = 90.0
                fish.heading = 90.0
                flower.heading = 90.0
                mouse.heading = 90.0
            }

            fun moveMouseVerticallyThroughLocation(location: Point2D) {
                workspace.launch {
                    resetObjects()
                    network.clearActivations()
                    val (x, y) = location
                    mouse.location = point(x, y + dispersion)
                    mouse.heading = 90.0
                    straightNeuron.activation = 1.0
                    workspace.iterateSuspend((2 * dispersion).toInt())
                    straightNeuron.activation = 0.0
                }
            }

            addButton("Cheese") {
                moveMouseVerticallyThroughLocation(cheeseLocation)
            }.apply {
                toolTipText = "Reset the objects and move the mouse straight up through the cheese."
            }
            addButton("Fish") {
                moveMouseVerticallyThroughLocation(fishLocation)
            }.apply {
                toolTipText = "Reset the objects and move the mouse straight up through the fish."
            }
            addButton("Flower") {
                moveMouseVerticallyThroughLocation(flowerLocation)
            }.apply {
                toolTipText = "Reset the objects and move the mouse straight up through the flower."
            }
            addButton("Cheese > flower") {
                workspace.launch {
                    resetObjects()
                    network.clearActivations()
                    val (x, y) = cheeseLocation
                    mouse.location = point(x, y + dispersion)
                    mouse.heading = 90.0
                    straightNeuron.activation = 1.0
                    workspace.iterateSuspend((dispersion * .80).toInt())
                    rightNeuron.activation = 1.5
                    workspace.iterateSuspend(25)
                    rightNeuron.activation = 0.0
                    workspace.iterateSuspend((dispersion * 1.5).toInt())
                    straightNeuron.activation = 0.0
                }
            }.apply {
                toolTipText = "Move the mouse up to the cheese, then turn it right toward the flower."
            }
            addButton("Cheese > fish") {
                workspace.launch {
                    resetObjects()
                    network.clearActivations()
                    val (x, y) = cheeseLocation
                    mouse.location = point(x, y + dispersion)
                    mouse.heading = 90.0
                    straightNeuron.activation = 1.0
                    workspace.iterateSuspend((dispersion * .80).toInt())
                    leftNeuron.activation = 1.5
                    workspace.iterateSuspend(25)
                    leftNeuron.activation = 0.0
                    workspace.iterateSuspend((dispersion * 1.5).toInt())
                    straightNeuron.activation = 0.0
                }
            }.apply {
                toolTipText = "Move the mouse up to the cheese, then turn it left toward the fish."
            }
            addButton("Random motion") {
                workspace.launch {
                    resetObjects()
                    network.clearActivations()
                    cheese.randomizeLocationAndHeading()
                    flower.randomizeLocationAndHeading()
                    fish.randomizeLocationAndHeading()
                    cheese.speed = 2.0
                    flower.speed = 2.0
                    fish.speed = 2.0
                    val (x, y) = cheeseLocation
                    mouse.location = point(odorWorld.width/2, odorWorld.height/2)
                    mouse.heading = 90.0
                    straightNeuron.activation = 0.0
                    workspace.iterateSuspend(200)
                    cheese.speed = 0.0
                    flower.speed = 0.0
                    fish.speed = 0.0
                }
            }.apply {
                toolTipText = "Place the mouse at the center and let the cheese, fish, and flower drift randomly past it for 200 steps."
            }
        }


        val haloColoringManager = HaloColoringManager()
        plot.projector.coloringManager = haloColoringManager

        workspace.addUpdateAction(updateAction("Color projection points") {
            val predictedState = predictionNet.activationArray
            haloColoringManager.customCenter = DataPoint(predictedState)
            haloColoringManager.radius = errorNeuron.activation + 0.2
        })
    }


}

/** Room between neurons for labels such as "Straight" and "Cheese" to sit side by side without overlapping. */
private const val LABELED_NEURON_SPACING = 58.0
