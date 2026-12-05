/**
 * The fifth coupling demo: a Braitenberg vehicle with no network, wired from its smell sensors to its motors by
 * couplings alone. Element picks the cheese smell out of each sensor's smell vector, Scale sets how hard the vehicle
 * turns, and Offset and Coerce in give it a baseline speed and a top speed.
 */
package org.simbrain.custom_sims.simulations.feature_demos.couplings

import org.simbrain.custom_sims.*
import org.simbrain.util.SmellSource
import org.simbrain.util.decayfunctions.LinearDecayFunction
import org.simbrain.util.getDesktopComponentAs
import org.simbrain.util.place
import org.simbrain.world.odorworld.OdorWorldComponent
import org.simbrain.world.odorworld.OdorWorldDesktopComponent
import org.simbrain.world.odorworld.effectors.StraightMovement
import org.simbrain.world.odorworld.effectors.Turning
import org.simbrain.world.odorworld.entities.EntityType
import org.simbrain.world.odorworld.entities.OdorWorldEntity
import org.simbrain.world.odorworld.fitWorldToFrameSize
import org.simbrain.world.odorworld.sensors.SmellSensor
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.couplings.*

val coupledVehicle = newSim("coupling_vehicle") {
    workspace.clearWorkspace()

    val worldComponent = addOdorWorldComponent(WORLD)
    val world = worldComponent.world
    world.wrapAround = true

    val mouse = world.addEntity(START_X, START_Y, EntityType.Mouse).apply { heading = START_HEADING }
    val left = SmellSensor().apply { theta = 22.5; radius = 50.0; label = "Left smell" }
    val right = SmellSensor().apply { theta = -22.5; radius = 50.0; label = "Right smell" }
    mouse.addSensor(left)
    mouse.addSensor(right)
    mouse.addDefaultEffectors()

    world.addEntity(CHEESE_X, CHEESE_Y, EntityType.Swiss).apply {
        smellSource = SmellSource(doubleArrayOf(1.0)).apply { decayFunction = LinearDecayFunction(SMELL_RANGE) }
    }

    couplingManager.wire(mouse, Wiring.PURSUER, INITIAL_GAIN)
    with(couplingManager) {
        val straight = mouse.effectors.filterIsInstance<StraightMovement>().first()
        left.getProducer(left::smellVector) via ElementOperation(0) via ScaleOperation(2.0) via
                OffsetOperation(0.5) via CoerceInOperation(0.0, 1.5) couple straight.getConsumer(straight::setAmount)
    }

    setUpCoupledVehicle(workspace)

    addSidebarInfo(
        """
        # Vehicle wired by couplings

        A [Braitenberg vehicle](https://en.wikipedia.org/wiki/Braitenberg_vehicle) turns toward or away from a
        smell depending on how its sensors are wired to its motors. Usually that wiring is a small network. This
        vehicle has no network at all. Each sensor is coupled straight to a motor, and
        [transforms](https://docs.simbrain.net/docs/workspace/couplings.html#transforms) on the couplings do
        the work that neurons and weights would otherwise do.

        # Simulation Details

        The mouse has a smell sensor on each side and three motors: turn left, turn right, and go straight. It
        has three couplings.

        - Each turn coupling runs `Element [0]`, then `Scale`. A smell sensor produces an array, one entry per
          kind of smell, and `Element [0]` picks out the cheese smell. `Scale` sets how hard the mouse turns,
          like a synapse weight.
        - The straight coupling, from the left sensor, runs `Element [0]`, `Scale ×2`, `Offset +0.5`, and
          `Coerce in [0, 1.5]`. `Offset` gives a baseline speed, so the mouse keeps moving when it smells nothing,
          and `Coerce in` caps its top speed.

        Wired as a `Pursuer`, each sensor drives the turn toward its own side, so the mouse turns toward the
        stronger smell. Wired as an `Avoider`, each sensor drives the turn away from its side.

        To see or edit the couplings, open `View > Open coupling manager...`.

        ## Control Panel Settings

        - `Wiring`: A `Pursuer` turns toward the cheese, an `Avoider` turns away from it.
        - `Turn gain`: The factor in each turn coupling's `Scale`.
        - `Reset mouse`: Puts the mouse back where it started.

        # Activities

        ## Activity 1: Pursuer
        1. Press play.
            - The mouse starts out facing away from the cheese, turns toward it, and speeds up as the smell gets
              stronger. It stops when its nose reaches the cheese.
        2. Drag the cheese somewhere else.
            - The mouse turns and follows it.

        ## Activity 2: Avoider
        1. Set `Wiring` to `Avoider` and press `Reset mouse`.
            - The mouse turns away from the cheese and keeps its distance.

        ## Activity 3: Gain
        1. Set `Wiring` to `Pursuer`, set `Turn gain` to 2, and press `Reset mouse`.
            - The mouse curves toward the cheese, but too weakly to reach it. It misses and wanders off.
        2. Set `Turn gain` to 0 and press `Reset mouse`.
            - The mouse does not turn at all and runs straight ahead at its baseline speed.

        ## Explore further
        - In the coupling manager, change the straight coupling's `Offset` to 0. The mouse stops when it is far
          from the cheese.
        - Compare `Simulations > Braitenberg > Pursuer`, which does the same job with a small network.

        # References

        Braitenberg, V. (1986). [_Vehicles: Experiments in synthetic psychology_](https://mitpress.mit.edu/9780262521123/vehicles/). MIT Press.
        """.trimIndent(),
        width = 320
    )
}.registerReopenFunction { workspace -> setUpCoupledVehicle(workspace) }

enum class Wiring(private val label: String) {
    PURSUER("Pursuer"), AVOIDER("Avoider");

    override fun toString() = label
}

private const val WORLD = "Odor World"
private const val START_X = 80
private const val START_Y = 320
private const val START_HEADING = 0.0
private const val CHEESE_X = 260
private const val CHEESE_Y = 120
private const val INITIAL_GAIN = 10.0
private const val SMELL_RANGE = 400.0

/**
 * Replace the mouse's turn couplings with ones for [wiring], each running Element [0] then Scale ×[gain]. The left
 * sensor is the mouse's first sensor and the left turn its first [Turning] effector.
 */
fun CouplingManager.wire(mouse: OdorWorldEntity, wiring: Wiring, gain: Double) {
    val (left, right) = mouse.sensors.filterIsInstance<SmellSensor>()
    val (turnLeft, turnRight) = mouse.effectors.filterIsInstance<Turning>()
    removeCouplings(couplings.filter { it.consumer.baseObject === turnLeft || it.consumer.baseObject === turnRight })
    val targets = when (wiring) {
        Wiring.PURSUER -> listOf(left to turnLeft, right to turnRight)
        Wiring.AVOIDER -> listOf(left to turnRight, right to turnLeft)
    }
    targets.forEach { (sensor, turn) ->
        sensor.getProducer(sensor::smellVector) via ElementOperation(0) via ScaleOperation(gain) couple
                turn.getConsumer(turn::setAmount)
    }
}

private fun CouplingManager.setTurnGain(gain: Double) {
    couplings.filter { it.consumer.baseObject is Turning }.forEach {
        setTransforms(it, listOf(ElementOperation(0), ScaleOperation(gain)))
    }
}

private suspend fun SimulationScope.setUpCoupledVehicle(workspace: Workspace) {
    val worldComponent = workspace.componentList.filterIsInstance<OdorWorldComponent>().first()
    val mouse = worldComponent.world.entityList.first { it.entityType == EntityType.Mouse }
    val leftSensor = mouse.sensors.filterIsInstance<SmellSensor>().first()
    val leftTurn = mouse.effectors.filterIsInstance<Turning>().first()
    var wiring = if (workspace.couplingManager.couplings.any {
            it.producer.baseObject === leftSensor && it.consumer.baseObject === leftTurn
        }) Wiring.PURSUER else Wiring.AVOIDER
    var gain = workspace.couplingManager.couplings.filter { it.consumer.baseObject is Turning }
        .flatMap { it.transforms }.filterIsInstance<ScaleOperation>().firstOrNull()?.factor ?: INITIAL_GAIN

    withGui {
        createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
            addComboBox("Wiring", Wiring.entries, wiring,
                toolTip = "A pursuer turns toward the cheese, an avoider turns away from it. Takes effect while the simulation runs.") {
                wiring = it
                workspace.couplingManager.wire(mouse, wiring, gain)
            }
            addSlider("Turn gain", 0.0, 40.0, gain, 1.0, toolTip = "How hard the mouse turns for a given smell. Takes effect while the simulation runs.") {
                gain = it
                workspace.couplingManager.setTurnGain(gain)
            }
            addSeparator()
            addButton("Reset mouse") {
                mouse.setLocation(START_X, START_Y)
                mouse.heading = START_HEADING
            }.apply { toolTipText = "Put the mouse back where it started." }
        }.awaitLayout().also { controlPanel ->
            place(worldComponent, controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP, 460, 460)
        }
        worldComponent.getDesktopComponentAs<OdorWorldDesktopComponent>().fitWorldToFrameSize()
    }
}
