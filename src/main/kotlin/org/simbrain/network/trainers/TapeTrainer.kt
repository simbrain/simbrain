/**
 * The trainer for tape-backed op-plan models and its editable settings. The settings belong to whatever owns the
 * model, which saves them; the trainer itself is rebuilt with the model and is never saved.
 */
package org.simbrain.network.trainers

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.simbrain.network.events.TrainerEvents
import org.simbrain.network.events.TrainingStats
import org.simbrain.network.llm.TinyLmModel
import org.simbrain.util.propertyeditor.CopyableObject
import org.simbrain.util.propertyeditor.GuiEditable
import kotlin.random.Random

class TapeTrainerConfig : CopyableObject {

    var stoppingCondition by GuiEditable(
        initValue = SupervisedTrainer.StoppingCondition(),
        description = "Conditions for automatically stopping training. By default training runs until stopped; " +
            "optionally stop after max iterations, error threshold, or early stopping",
        showDetails = false,
        order = 10,
    )

    var testConfiguration by GuiEditable(
        initValue = SupervisedTrainer.TestConfiguration(),
        description = "Settings for testing the model on the testing text during training, to see how well " +
            "what it learns carries over to text it was not trained on",
        showDetails = false,
        order = 20,
    )

    var computeAccuracy by GuiEditable(
        initValue = true,
        description = "Calculate and display how often the model's most probable next token is the correct one",
        order = 30,
    )

    var showEffectiveStepSize by GuiEditable(
        initValue = false,
        description = "Display the average size of the optimizer's per-parameter updates, which helps diagnose " +
            "training that stalls or diverges",
        order = 40,
    )

    override val name = "Trainer properties"

    override fun copy() = TapeTrainerConfig().also {
        it.stoppingCondition = stoppingCondition.copy()
        it.testConfiguration = testConfiguration.copy()
        it.computeAccuracy = computeAccuracy
        it.showEffectiveStepSize = showEffectiveStepSize
    }
}

/**
 * Trainer for tape-backed op-plan models ([TinyLmModel]): the same outer loop the
 * classic [SupervisedTrainer] runs — serialized task queue, iteration counting, stopping
 * conditions, test cadence, [TrainerEvents] feeding the same plots and readouts — but the
 * per-iteration body is one epoch of tape train steps over token windows instead of Smile
 * backprop over flattened one-hot rows.
 *
 * @param redrawParameters gives the model new parameters for [randomize]. An owner that shows the model replaces it
 * to keep its own state in step with the redraw.
 */
class TapeTrainer(
    val model: TinyLmModel,
    var config: TapeTrainerConfig = TapeTrainerConfig(),
    private val redrawParameters: () -> Unit = { model.reinitialize(Random.nextLong()) },
) : CoroutineScope, IterativeTrainer {

    val job = SupervisorJob()

    override val coroutineContext = Dispatchers.Default + job

    override val events = TrainerEvents()

    /** Token windows: input token ids paired with next-token target ids (-1 = unsupervised). */
    var trainingWindows: List<Pair<IntArray, IntArray>> = emptyList()

    var testingWindows: List<Pair<IntArray, IntArray>> = emptyList()

    val stoppingCondition get() = config.stoppingCondition

    var learningRate: Float
        get() = model.adam.learningRate
        set(value) {
            model.adam.learningRate = value
        }

    override var iteration = 0
        set(value) {
            field = value
            if (value == 0) {
                events.iterationReset.fire()
                // The count can be reset from outside the task queue, so keep the optimizer whole for a train step
                synchronized(model) { model.adam.reset() }
            }
        }

    override var lastTrainingError = 0.0
        private set

    override var lastTrainingAccuracy: Double? = null
        private set

    override var lastTestingAccuracy: Double? = null
        private set

    override val lastEffectiveStepSize: Double? get() = model.adam.effectiveStepSize

    @Volatile
    override var isRunning = false
        private set

    private val processorChannel = Channel<Pair<Task, CompletableDeferred<Unit>>>(capacity = Channel.UNLIMITED)

    private enum class Task { Start, Train, Stop, Randomize }

    init {
        launch {
            for ((task, signal) in processorChannel) {
                try {
                    when (task) {
                        Task.Start -> startHandler()
                        Task.Train -> trainOnceHandler()
                        Task.Stop -> stopHandler()
                        Task.Randomize -> randomizeHandler()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                    synchronized(model) { isRunning = false }
                    events.endTraining.fire()
                } finally {
                    signal.complete(Unit)
                }
            }
        }
    }

    private suspend fun submitTask(task: Task): CompletableDeferred<Unit> {
        val signal = CompletableDeferred<Unit>()
        processorChannel.send(task to signal)
        return signal
    }

    override suspend fun startTraining() {
        submitTask(Task.Start).await()
    }

    override suspend fun stopTraining() {
        submitTask(Task.Stop).await()
    }

    override suspend fun trainOnce() {
        submitTask(Task.Train).await()
    }

    override suspend fun randomize() {
        submitTask(Task.Randomize).await()
    }

    /**
     * A redrawn model has trained for no iterations, so the count, the optimizer, the last results and the best
     * testing error that early stopping compares against start over.
     */
    private fun randomizeHandler() {
        redrawParameters()
        lastTrainingError = 0.0
        lastTrainingAccuracy = null
        lastTestingAccuracy = null
        stoppingCondition.resetEarlyStopping()
        iteration = 0
    }

    private suspend fun startHandler() {
        synchronized(model) {
            if (model.midWalk) return
            stoppingCondition.startRun(iteration)
            isRunning = true
        }
        events.beginTraining.fire()
        submitTask(Task.Train)
    }

    private fun stopHandler() {
        synchronized(model) { isRunning = false }
        events.endTraining.fire()
    }

    private suspend fun trainOnceHandler() {
        if (synchronized(model) { model.midWalk }) {
            stopHandler()
            return
        }
        if (trainingWindows.isEmpty()) {
            stopHandler()
            return
        }
        iteration++
        val computeAccuracy = config.computeAccuracy

        var totalLoss = 0.0
        var accuracySum = 0.0
        for ((tokens, targets) in trainingWindows) {
            val walkStarted = synchronized(model) {
                if (model.midWalk) true
                else {
                    totalLoss += model.trainStep(tokens, targets)
                    if (computeAccuracy) accuracySum += accuracyOf(targets)
                    false
                }
            }
            if (walkStarted) {
                stopHandler()
                return
            }
        }
        lastTrainingError = totalLoss / trainingWindows.size
        lastTrainingAccuracy = if (computeAccuracy) accuracySum / trainingWindows.size else null

        val shouldTest = with(config.testConfiguration) {
            enabled && testingWindows.isNotEmpty() && iteration % testFrequency.coerceAtLeast(1) == 0
        }
        var testError: Double? = null
        var testAccuracy: Double? = null
        if (shouldTest) {
            var testLoss = 0.0
            var testAccuracySum = 0.0
            for ((tokens, targets) in testingWindows) {
                val walkStarted = synchronized(model) {
                    if (model.midWalk) true
                    else {
                        model.setSample(tokens, targets)
                        testLoss += model.forward()
                        if (computeAccuracy) testAccuracySum += accuracyOf(targets)
                        false
                    }
                }
                if (walkStarted) {
                    stopHandler()
                    return
                }
            }
            testError = testLoss / testingWindows.size
            if (computeAccuracy) {
                testAccuracy = testAccuracySum / testingWindows.size
                lastTestingAccuracy = testAccuracy
            }
        }

        events.errorUpdated.fire(TrainingStats(
            trainingError = lastTrainingError,
            testingError = testError,
            trainingAccuracy = lastTrainingAccuracy,
            testingAccuracy = testAccuracy,
            effectiveStepSize = model.adam.effectiveStepSize,
        ))

        if (isRunning) {
            if (stoppingCondition.validate(iteration, lastTrainingError, testError)) {
                submitTask(Task.Stop)
            } else {
                submitTask(Task.Train)
            }
        }
    }

    /** Fraction of supervised positions whose argmax prediction matches the target. */
    private fun accuracyOf(targets: IntArray): Double {
        val probs = model.probs.tensor
        var correct = 0
        var supervised = 0
        for (position in targets.indices) {
            val target = targets[position]
            if (target < 0) continue
            supervised++
            var best = 0
            for (c in 1 until probs.cols) {
                if (probs[position, c] > probs[position, best]) best = c
            }
            if (best == target) correct++
        }
        return if (supervised > 0) correct.toDouble() / supervised else 0.0
    }
}
