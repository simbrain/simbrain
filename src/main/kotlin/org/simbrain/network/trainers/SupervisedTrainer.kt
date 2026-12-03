/**
 * Drives supervised training for a [SupervisedNetwork]: one task loop processes start, train, stop and randomize
 * requests in order so a training step never overlaps another, computing gradients through the network's layers
 * and applying the configured optimizer. A failing task fails only its own request and ends any run in progress;
 * the loop itself always survives. Subclasses such as the BPTT trainer override the batch step.
 */
package org.simbrain.network.trainers

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.simbrain.network.core.*
import org.simbrain.network.events.TrainerEvents
import org.simbrain.network.events.TrainingStats
import org.simbrain.network.tensor.Blas
import org.simbrain.network.trainers.SupervisedTrainer.*
import org.simbrain.util.UserParameter
import org.simbrain.util.XStreamNotRestored
import org.simbrain.util.propertyeditor.CopyableObject
import org.simbrain.util.propertyeditor.EditableObject
import org.simbrain.util.propertyeditor.GuiEditable
import org.simbrain.util.sumOfSquares
import org.simbrain.util.toColumnVector
import smile.math.matrix.Matrix
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.reflect.KFunction


/**
 * A trainer's habit of consuming rows in contiguous groups rather than one at a time, described so
 * that the training data table can draw the group boundaries.
 *
 * @param size how many consecutive rows make up one group
 * @param caption a sentence for the table explaining what the boundaries mean
 */
class RowGrouping(val size: Int, val caption: String)

/**
 * Editable config object for supervised trainer.
 */
open class SupervisedTrainerConfig(lossFunctionProvider: KFunction<List<Class<out EditableObject>>>? = null): CopyableObject {

    var lossFunction:BackpropLossFunction by GuiEditable(
        initValue = BackpropLossFunction.SSE,
        description = "Loss function used to measure prediction error. SSE/MSE for regression; cross entropy for classification",
        typeMapProvider = lossFunctionProvider
    )

    var optimizer: Optimizer by GuiEditable(
        initValue = AdamOptimizer(),
        description = "Optimization algorithm for updating network weights.",
        showDetails = false,
        order = 20
    )

    @UserParameter(
        label = "Update type", 
        description = "Training update method. Stochastic updates after each random example; Sequential online processes all examples in order; Epoch processes entire dataset; Batch processes fixed-size random batches",
        showDetails = false, 
        order = 30
    )
    open var updateType: UpdateMethod = UpdateMethod.Epoch()

    var weightInitializationStrategy: WeightInitializationStrategy by GuiEditable(
        initValue = Xavier(),
        description = "Strategy for initializing network weights. Xavier for general use, He for ReLU networks, LeCun for SELU networks",
        showDetails = false,
        order = 40
    )

    var stoppingCondition by GuiEditable(
        initValue = StoppingCondition(),
        description = "Conditions for automatically stopping training. By default training runs until stopped; optionally stop after max iterations, error threshold, or early stopping",
        showDetails = false,
        order = 50
    )

    var testConfiguration by GuiEditable(
        initValue = TestConfiguration(),
        description = "Settings for testing the network on validation data during training to monitor generalization performance",
        showDetails = false,
        order = 60
    )

    @UserParameter(
        label = "Compute accuracy",
        description = "Calculate and display classification accuracy for networks with one-hot encoded targets",
        order = 70
    )
    var computeAccuracy by GuiEditable(
        initValue = false,
        description = "Calculate and display classification accuracy for networks with one-hot encoded targets",
        order = 70
    )

    var showEffectiveStepSize by GuiEditable(
        initValue = false,
        description = "Display the average size of the optimizer's per-parameter updates, which helps diagnose training that stalls or diverges",
        order = 80
    )

    /**
     * Null when each row is an independent example, which is the case for every trainer that does not
     * read its data as a sequence.
     *
     * Deliberately not a [GuiEditable]: it is derived from settings the user already has rather than
     * being one of its own.
     *
     * Groups are assumed to start at row zero and to be the same size throughout, which is what makes a
     * fixed banding in the table honest. A trainer using a sliding window would break that assumption,
     * and should show the window currently being trained rather than a fixed grouping.
     */
    open val rowGrouping: RowGrouping? get() = null

    override val name = "Optimizer properties"

    /**
     * The current [optimizer]'s learning rate. It is saved with the optimizer, and a value saved under this name is not
     * read back, since it could be applied after the optimizer's own.
     */
    @XStreamNotRestored
    var learningRate: Double
        get() = optimizer.learningRate
        set(value) {
            optimizer.learningRate = value
        }

    fun <T: SupervisedTrainerConfig> copyCurrentInto(toCopy: T) = toCopy.also {
        it.lossFunction = lossFunction
        it.optimizer = optimizer.copy()
        it.updateType = updateType.copy()
        it.weightInitializationStrategy = weightInitializationStrategy.copy()
        it.stoppingCondition = stoppingCondition.copy()
        it.testConfiguration = testConfiguration.copy()
        it.computeAccuracy = computeAccuracy
        it.showEffectiveStepSize = showEffectiveStepSize
    }

    override fun copy() = copyCurrentInto(SupervisedTrainerConfig())
}

/**
 * Manage iteration-based training algorithms for [SupervisedNetwork], which in turn has a [SupervisedTrainerConfig].
 */
open class SupervisedTrainer(val network: Network, val supervisedNetwork: SupervisedNetwork) : CoroutineScope, IterativeTrainer {

    val job = SupervisorJob()

    override val coroutineContext = Dispatchers.Default + job

    val config = supervisedNetwork.trainerConfig

    final override var iteration = 0
        set(value) {
            field = value
            if (value == 0) {
                events.iterationReset.fire()
                config.optimizer.reset()
            }
        }

    /**
     * Used when reopening the trainer controls so user knows where things left off
     */
    final override var lastTrainingError = 0.0

    /**
     * Last training accuracy (only available for softmax networks)
     */
    final override var lastTrainingAccuracy: Double? = null

    /**
     * Last testing accuracy (only available for softmax networks)
     */
    final override var lastTestingAccuracy: Double? = null

    /**
     * Accumulator for batch accuracy calculation (avoids recomputing forward passes)
     */
    private var batchAccuracySum = 0.0
    private var batchSampleCount = 0

    /**
     * RMS of the optimizer's per-parameter update from the most recent training iteration.
     * Computed across all weights, synapse-group weights, and biases that were updated.
     */
    final override var lastEffectiveStepSize: Double? = null
        private set

    private var stepSquaredSum = 0.0
    private var stepParamCount = 0

    private fun recordOptimizerUpdate(update: Matrix) {
        stepSquaredSum += update.sumOfSquares()
        stepParamCount += update.nrow() * update.ncol()
    }

    final override var isRunning = false

    private var stoppingConditionReached = false

    final override val events = TrainerEvents()

    // Task queue
    val processorChannel = Channel<Pair<TrainerTask, CompletableDeferred<Unit>>>(capacity = Channel.UNLIMITED)

    init {
        // Wait for incoming tasks and ensures each one is completed before the next one begins. A failing task
        // must fail its own signal and leave the loop running; otherwise every later caller waits forever.
        launch(coroutineContext) {
            for (event in processorChannel) {
                val (task, signal) = event
                try {
                    when (task) {
                        TrainerTask.Start -> startTrainingHandler()
                        TrainerTask.Train -> trainOnceHandler()
                        TrainerTask.Stop -> stopTrainingHandler()
                        TrainerTask.Randomize -> {
                            supervisedNetwork.initWeights()
                            supervisedNetwork.initBiases()
                            // New parameters have trained for no iterations: the count, the optimizer (reset
                            // with the count), the last results and the best testing error that early stopping
                            // compares against start over
                            lastTrainingError = 0.0
                            lastTrainingAccuracy = null
                            lastTestingAccuracy = null
                            lastEffectiveStepSize = null
                            config.stoppingCondition.resetEarlyStopping()
                            iteration = 0
                        }
                    }
                    signal.complete(Unit)
                } catch (e: CancellationException) {
                    signal.completeExceptionally(e)
                    throw e
                } catch (e: Throwable) {
                    // Throwable, not Exception: an error such as running out of memory must not kill the
                    // loop either. A run in progress is ended so the dialog leaves its running state.
                    System.err.println("Trainer task $task failed: $e")
                    e.printStackTrace()
                    if (isRunning) stopTrainingHandler()
                    signal.completeExceptionally(e)
                }
            }
        }
    }

    private suspend fun submitTask(task: TrainerTask): CompletableDeferred<Unit> {
        val signal = CompletableDeferred<Unit>()
        processorChannel.send(task to signal)
        return signal
    }

    final override suspend fun startTraining() {
        submitTask(TrainerTask.Start).await()
    }

    private suspend fun startTrainingHandler() {
        // Clear stopping condition flag to allow continued training
        stoppingConditionReached = false

        config.stoppingCondition.startRun(iteration)
        isRunning = true
        events.beginTraining.fire()
        submitTask(TrainerTask.Train)
    }

    final override suspend fun stopTraining() {
        submitTask(TrainerTask.Stop).await()
    }

    private suspend fun stopTrainingHandler() {
        isRunning = false
        events.endTraining.fire()
    }

    final override suspend fun trainOnce() {
        submitTask(TrainerTask.Train).await()
    }

    private suspend fun trainOnceHandler() {
        iteration++

        // Reset batch accuracy accumulators
        batchAccuracySum = 0.0
        batchSampleCount = 0
        stepSquaredSum = 0.0
        stepParamCount = 0
        
        with(config.updateType) {
            lastTrainingError = when (this) {
                is UpdateMethod.Stochastic -> trainRow(Random.nextInt(supervisedNetwork.trainingSet.size))
                is UpdateMethod.Epoch -> trainBatch(0 until supervisedNetwork.trainingSet.size)
                is UpdateMethod.Batch -> {
                    val startIndex = Random.nextInt(0, supervisedNetwork.trainingSet.size - batchSize + 1)
                    val endIndex = startIndex + batchSize
                    trainBatch(startIndex until  endIndex)
                }
                is UpdateMethod.SequentialOnline -> {
                    // Process all examples in order, updating weights after each one
                    var totalError = 0.0
                    for (i in 0 until supervisedNetwork.trainingSet.size) {
                        totalError += trainBatch(i until i + 1)
                    }
                    totalError / supervisedNetwork.trainingSet.size
                }
            }
        }
        
        // Use accumulated accuracy from batch training (much faster!)
        lastTrainingAccuracy = if (config.computeAccuracy && batchSampleCount > 0) {
            batchAccuracySum / batchSampleCount
        } else {
            null
        }

        lastEffectiveStepSize = if (stepParamCount > 0) sqrt(stepSquaredSum / stepParamCount) else null
        
        val shouldComputeTest = config.testConfiguration.enabled && supervisedNetwork.testingSet.size > 0 && 
                                iteration % config.testConfiguration.testFrequency.coerceAtLeast(1) == 0
        
        val testError = if (shouldComputeTest) {
            computeTestError()
        } else {
            null
        }
        
        // Compute test accuracy when test error is computed and accuracy is enabled
        val testAccuracy = if (shouldComputeTest && config.computeAccuracy) {
            lastTestingAccuracy = computeTestAccuracy()
            lastTestingAccuracy
        } else {
            null
        }
        
        val trainingStats = TrainingStats(
            trainingError = lastTrainingError,
            testingError = testError,
            trainingAccuracy = lastTrainingAccuracy,
            testingAccuracy = testAccuracy,
            effectiveStepSize = lastEffectiveStepSize
        )
        events.errorUpdated.fire(trainingStats)
        if (isRunning) {
            if (config.stoppingCondition.validate(iteration, lastTrainingError, testError)) {
                stoppingConditionReached = true
                submitTask(TrainerTask.Stop)
            } else {
                submitTask(TrainerTask.Train)
            }
        } else {
            submitTask(TrainerTask.Stop)
        }
    }

    final override suspend fun randomize() {
        submitTask(TrainerTask.Randomize).await()
    }

    protected open fun trainRow(rowNum: Int): Double {
        return trainBatch(rowNum until rowNum + 1)
    }

    /**
     * Whether eligible networks train a batch as matrix products ([BatchedBackprop]) rather than one example at a
     * time. Both compute the same update; turned off to compare the two.
     */
    internal var batchedTrainingEnabled = true

    /**
     * @return the mean error for the batch
     */
    open fun trainBatch(rowRange: IntRange, probe: StructuredProbe? = null): Double {
        Blas.ensureDefaultThreads()
        val weightAccumulator: HashMap<WeightMatrix, Matrix> = HashMap()
        val synapseGroupAccumulator: HashMap<SynapseGroup, Matrix> = HashMap()
        val biasesAccumulator: HashMap<Layer, Matrix> = HashMap()
        val rawMatrixAccumulator: HashMap<Matrix, Matrix> = HashMap()

        // Probes record per-example intermediate values, which only the per-example path produces
        val batched = if (probe == null && batchedTrainingEnabled) BatchedBackprop.createOrNull(supervisedNetwork) else null
        val probeContext = probe?.createMapProbe("trainBatch")

        val error = if (batched != null && !rowRange.isEmpty()) {
            val result = with(network) {
                batched.run(
                    supervisedNetwork.trainingSet, rowRange, config.lossFunction, config.computeAccuracy,
                    weightAccumulator, biasesAccumulator
                )
            }
            batchAccuracySum += result.accuracySum
            batchSampleCount += result.accuracyCount
            result.lossSum
        } else with(supervisedNetwork) {
            rowRange.sumOf { rowNum ->
                val rowProbeContext = probeContext?.createMapProbe("trainRow-$rowNum")
                inputLayer.setActivations(trainingSet.inputs[rowNum])
                
                // Handle target reshaping for ActivationSequence outputs
                val targetVec = if (outputLayer is ActivationSequence) {
                    // Reshape flattened target back to sequence format
                    val flatTarget = trainingSet.targets[rowNum]
                    val sequenceLayer = outputLayer as ActivationSequence
                    val sequenceSize = sequenceLayer.sequenceSize
                    val vocabSize = sequenceLayer.size
                    
                    // Reshape from (1, sequenceSize * vocabSize) to (sequenceSize, vocabSize)
                    val reshapedTarget = Matrix(sequenceSize, vocabSize)
                    for (seqPos in 0 until sequenceSize) {
                        for (vocabPos in 0 until vocabSize) {
                            val flatIndex = seqPos * vocabSize + vocabPos
                            reshapedTarget[seqPos, vocabPos] = flatTarget[flatIndex]
                        }
                    }
                    reshapedTarget
                } else {
                    trainingSet.targets[rowNum].toColumnVector()
                }
                
                with(network) {
                    forwardPass()
                    rowProbeContext?.write("forwardPassOutputActivations", outputLayer.activations.clone())
                    
                    // Accumulate accuracy during training (reuse forward pass results)
                    if (config.computeAccuracy) {
                        val accuracy = classificationAccuracy(outputLayer.activations, targetVec)
                        if (accuracy != null) {
                            batchAccuracySum += accuracy
                            batchSampleCount++
                        }
                    }
                    
                    supervisedNetwork.layers.accumulateBackprop(
                        listOf(inputLayer),
                        targetVec,
                        outputLayer,
                        weightAccumulator,
                        synapseGroupAccumulator,
                        biasesAccumulator,
                        rawMatrixAccumulator,
                        lossFunction = config.lossFunction,
                        probe = rowProbeContext
                    )
                }
            }
        }

        // accumulateBackprop sums per-row deltas. Average them here so the optimizer sees a
        // per-sample-equivalent gradient, regardless of batch size. Adam-family optimizers are
        // scale-invariant (the constant cancels in m̂/√v̂), but non-normalizing optimizers like
        // BasicOptimizer need this averaging to stay stable as batch size changes. CnnTrainer already
        // does the same scaling.
        val batchScale = 1.0 / rowRange.count().coerceAtLeast(1)

        applyAccumulatedDeltas(
            weightAccumulator,
            synapseGroupAccumulator,
            biasesAccumulator,
            rawMatrixAccumulator,
            batchScale,
            probeContext
        )

        return error / rowRange.count()
    }

    /**
     * Hand the accumulated deltas to the optimizer and write them into the network's parameters. One
     * call is one optimizer step, so a trainer that updates more than once per iteration, such as
     * [BPTTTrainer] with its one step per unrolled window, calls this repeatedly.
     */
    protected fun applyAccumulatedDeltas(
        weightAccumulator: HashMap<WeightMatrix, Matrix>,
        synapseGroupAccumulator: HashMap<SynapseGroup, Matrix>,
        biasesAccumulator: HashMap<Layer, Matrix>,
        rawMatrixAccumulator: HashMap<Matrix, Matrix>,
        batchScale: Double,
        probeContext: StructuredProbe.MapProbe? = null
    ) {
        config.optimizer.beginStep()
        val weightAccumulatorContext = probeContext?.createMapProbe("weightAccumulators")

        weightAccumulatorContext?.writeAll(weightAccumulator) { wm, delta ->
            wm.displayName to delta
        }

        weightAccumulator.forEach { (wm, delta) ->
            val weightsDelta = config.optimizer.computeDelta(wm, wm.weights, delta.clone().mul(batchScale))
            weightAccumulatorContext?.write("delta_${wm.displayName}") { weightsDelta.clone() }
            recordOptimizerUpdate(weightsDelta)

            wm.weights.add(weightsDelta)
            weightAccumulatorContext?.write("weights_${wm.displayName}") { wm.weights.clone() }

            wm.events.updated.fire()
        }

        weightAccumulatorContext?.writeAll(synapseGroupAccumulator) { sg, delta ->
            sg.displayName to delta
        }

        synapseGroupAccumulator.forEach { (sg, delta) ->
            val weightMatrix = sg.getWeightMatrix()
            val delta = config.optimizer.computeDelta(sg, weightMatrix, delta.clone().mul(batchScale))
            weightAccumulatorContext?.write("delta_${sg.displayName}") { delta.clone() }
            recordOptimizerUpdate(delta)

            sg.setWeightMatrix(weightMatrix.add(delta))
            weightAccumulatorContext?.write("weights_${sg.displayName}") { sg.getWeightMatrix().clone() }

            sg.events.updated.fire()
        }


        probeContext?.createMapProbe("biasesAccumulator")?.writeAll(biasesAccumulator) { na, delta ->
            na.displayName to delta
        }

        val computeDeltaContext = probeContext?.createMapProbe("computeDelta")

        // A clamped layer's activations are forced rather than computed, so its biases cannot affect
        // anything the network produces. Applying deltas to them would let them drift on every batch,
        // and under time-unrolled training that drift compounds once per timestep. Deltas are still
        // accumulated above so that every Layer implementation stays comparable via probes.
        biasesAccumulator.filterKeys { !it.isClamped }.forEach { (na, delta) ->
            val delta = config.optimizer.computeDelta(na, na.biases, delta.clone().mul(batchScale))
            computeDeltaContext?.write(na.displayName, delta)
            recordOptimizerUpdate(delta)
            na.biases = na.biases.add(delta)
            na.events.updated.fire()
        }

        probeContext?.createMapProbe("updatedBiases")?.writeAll(biasesAccumulator) { na, _ -> na.displayName to na.biases.clone() }

        rawMatrixAccumulator.forEach { (matrix, delta) ->
            val update = config.optimizer.computeDelta(matrix, matrix, delta.clone().mul(batchScale))
            recordOptimizerUpdate(update)
            matrix.add(update)
        }

        probeContext?.write("rawMatrixAccumulator", rawMatrixAccumulator)
    }

    /**
     * Compute the error on the testing set
     */
    open suspend fun computeTestError(): Double {
        return supervisedNetwork.testingSet.sumOf { (input, target) ->
            // Handle input reshaping for ActivationSequence inputs
            if (supervisedNetwork.inputLayer is ActivationSequence) {
                supervisedNetwork.inputLayer.setActivations(input)
            } else {
                supervisedNetwork.inputLayer.activations = input.toColumnVector()
            }
            with(network) { supervisedNetwork.forwardPass() }
            val output = supervisedNetwork.outputLayer.activations
            
            // Handle target reshaping for ActivationSequence outputs
            val reshapedTarget = if (supervisedNetwork.outputLayer is ActivationSequence) {
                // Reshape flattened target back to sequence format
                val sequenceLayer = supervisedNetwork.outputLayer as ActivationSequence
                val sequenceSize = sequenceLayer.sequenceSize
                val vocabSize = sequenceLayer.size
                
                // Reshape from (sequenceSize * vocabSize, 1) to (sequenceSize, vocabSize)
                val reshapedTarget = Matrix(sequenceSize, vocabSize)
                for (seqPos in 0 until sequenceSize) {
                    for (vocabPos in 0 until vocabSize) {
                        val flatIndex = seqPos * vocabSize + vocabPos
                        reshapedTarget[seqPos, vocabPos] = target[flatIndex]
                    }
                }
                reshapedTarget
            } else {
                target.toColumnVector()
            }
            
            config.lossFunction.scalarLoss(output, reshapedTarget)
        } / supervisedNetwork.testingSet.size
    }

    /**
     * Compute the accuracy on the testing set
     */
    open suspend fun computeTestAccuracy(): Double {
        return supervisedNetwork.testingSet.mapNotNull { (input, target) ->
            // Handle input reshaping for ActivationSequence inputs
            if (supervisedNetwork.inputLayer is ActivationSequence) {
                supervisedNetwork.inputLayer.setActivations(input)
            } else {
                supervisedNetwork.inputLayer.activations = input.toColumnVector()
            }
            with(network) { supervisedNetwork.forwardPass() }
            val output = supervisedNetwork.outputLayer.activations
            
            // Handle target reshaping for ActivationSequence outputs
            val reshapedTarget = if (supervisedNetwork.outputLayer is ActivationSequence) {
                // Reshape flattened target back to sequence format
                val sequenceLayer = supervisedNetwork.outputLayer as ActivationSequence
                val sequenceSize = sequenceLayer.sequenceSize
                val vocabSize = sequenceLayer.size
                
                // Reshape from (sequenceSize * vocabSize, 1) to (sequenceSize, vocabSize)
                val reshapedTarget = Matrix(sequenceSize, vocabSize)
                for (seqPos in 0 until sequenceSize) {
                    for (vocabPos in 0 until vocabSize) {
                        val flatIndex = seqPos * vocabSize + vocabPos
                        reshapedTarget[seqPos, vocabPos] = target[flatIndex]
                    }
                }
                reshapedTarget
            } else {
                target.toColumnVector()
            }
            
            classificationAccuracy(output, reshapedTarget)
        }.let { validAccuracies ->
            if (validAccuracies.isEmpty()) 0.0 else validAccuracies.sum() / validAccuracies.size
        }
    }




    sealed class UpdateMethod: CopyableObject {
        class Stochastic : UpdateMethod() {
            override fun copy() = this
            override fun toString() = "Stochastic"
        }

        class Epoch : UpdateMethod() {
            override fun copy() = this
            override fun toString() = "Epoch"
        }

        class Batch(@UserParameter(
            label = "Batch size", 
            description = "Number of training examples processed together in each update. Larger batches are more stable but use more memory",
            minimumValue = 1.0, 
            order = 1
        ) var batchSize: Int = 5) : UpdateMethod() {
            override fun copy() = Batch(batchSize)
            override fun toString() = "Batch"
        }

        class SequentialOnline : UpdateMethod() {
            override fun copy() = this
            override fun toString() = "Sequential online"
        }

        override fun getTypeList(): List<Class<out CopyableObject>>? {
            return listOf(
                Stochastic::class.java,
                Epoch::class.java,
                Batch::class.java,
                SequentialOnline::class.java
            )
        }

        /**
         * Given the temporal nature of the rule, SequentialOnline should be used with SRN
         */
        fun srnTypeList() = listOf(SequentialOnline::class.java)

        /**
         * BPTT reads a whole epoch as one time-ordered sequence and then splits it into unrolled
         * windows itself, applying an update per window, so it takes the full row range at once.
         */
        fun bpttTypeList() = listOf(Epoch::class.java)

        abstract override fun copy(): UpdateMethod
    }

    /**
     * Every condition is off by default, so a run continues until the user stops it.
     *
     * Max iterations counts from the start of the current run rather than from iteration zero, so pressing play
     * again after it fires trains for another [maxIterations] instead of stopping after a single iteration.
     */
    class StoppingCondition: CopyableObject {
        var useMaxIterations by GuiEditable(
            initValue = false,
            description = "Stop training after a fixed number of iterations, counted from when training starts",
            order = 0
        )
        var maxIterations by GuiEditable(
            initValue = 10_000,
            description = "Training stops after this many iterations of the current run",
            order = 1,
            conditionallyEnabledBy = StoppingCondition::useMaxIterations
        )
        var useErrorThreshold by GuiEditable(
            initValue = false,
            description = "Stop training when error falls below specified threshold",
            order = 2
        )
        var errorThreshold by GuiEditable(
            0.1,
            description = "Training stops when error falls below this value",
            order = 3,
            conditionallyEnabledBy = StoppingCondition::useErrorThreshold
        )
        
        var useEarlyStopping by GuiEditable(
            initValue = false,
            order = 4,
            description = "Stop training when test error stops improving (requires test data)"
        )
        var earlyStoppingPatience by GuiEditable(
            initValue = 5,
            order = 5,
            description = "Number of test evaluations to wait for improvement before stopping",
            conditionallyEnabledBy = StoppingCondition::useEarlyStopping
        )
        var earlyStoppingMinDelta by GuiEditable(
            initValue = 0.0,
            order = 6,
            description = "Minimum improvement required to reset patience counter",
            conditionallyEnabledBy = StoppingCondition::useEarlyStopping
        )
        
        // Internal state for early stopping (not serialized)
        @Transient
        private var bestTestError = Double.MAX_VALUE
        @Transient
        private var patienceCounter = 0
        @Transient
        private var runStartIteration = 0

        override fun copy(): StoppingCondition {
            return StoppingCondition().also {
                it.useMaxIterations = useMaxIterations
                it.maxIterations = maxIterations
                it.useErrorThreshold = useErrorThreshold
                it.errorThreshold = errorThreshold
                it.useEarlyStopping = useEarlyStopping
                it.earlyStoppingPatience = earlyStoppingPatience
                it.earlyStoppingMinDelta = earlyStoppingMinDelta
                // Don't copy transient state - let it reset
            }
        }

        fun validate(iterations: Int, trainingError: Double, testError: Double? = null): Boolean {
            // The iteration counter was reset mid-run, so count from the reset instead
            if (iterations < runStartIteration) runStartIteration = 0
            val iterationsThisRun = iterations - runStartIteration

            // Check standard stopping conditions
            val standardStop = (useMaxIterations && iterationsThisRun >= maxIterations) || (useErrorThreshold && trainingError < errorThreshold)
            
            // Check early stopping if enabled and test error is available
            val earlyStop = if (useEarlyStopping && testError != null) {
                checkEarlyStopping(testError)
            } else {
                false
            }
            
            return standardStop || earlyStop
        }
        
        private fun checkEarlyStopping(testError: Double): Boolean {
            val improvement = bestTestError - testError
            
            if (improvement > earlyStoppingMinDelta) {
                // Improvement found - reset patience and update best error
                bestTestError = testError
                patienceCounter = 0
                return false
            } else {
                // No improvement - increment patience
                patienceCounter++
                return patienceCounter >= earlyStoppingPatience
            }
        }
        
        /**
         * Call when training starts, with the trainer's iteration count at that moment.
         */
        fun startRun(currentIteration: Int) {
            runStartIteration = currentIteration
            resetEarlyStopping()
        }

        /**
         * Reset early stopping state
         */
        fun resetEarlyStopping() {
            bestTestError = Double.MAX_VALUE
            patienceCounter = 0
        }
        
        /**
         * Get current early stopping status for display
         */
        fun getEarlyStoppingStatus(): String? {
            return if (useEarlyStopping) {
                "Best test error: ${if (bestTestError == Double.MAX_VALUE) "N/A" else "%.6f".format(bestTestError)}, Patience: $patienceCounter/$earlyStoppingPatience"
            } else {
                null
            }
        }
    }

    class TestConfiguration: CopyableObject {
        var enabled by GuiEditable(
            initValue = true,
            description = "Enable testing on validation data during training to monitor generalization performance",
            order = 1
        )

        var testFrequency by GuiEditable(
            initValue = 10,
            description = "How often to test on validation data (every N training iterations)",
            min = 1,
            order = 2,
            conditionallyEnabledBy = TestConfiguration::enabled
        )

        override fun copy(): TestConfiguration {
            return TestConfiguration().also {
                it.enabled = enabled
                it.testFrequency = testFrequency
            }
        }
    }

    sealed class TrainerTask {
        object Start : TrainerTask()
        object Train : TrainerTask()
        object Stop : TrainerTask()
        object Randomize : TrainerTask()
    }

}

class SRNTrainerConfig(lossFunctionProvider: KFunction<List<Class<out EditableObject>>>? = null): SupervisedTrainerConfig(lossFunctionProvider) {

    init {
        testConfiguration.enabled = false
    }

    override var updateType: UpdateMethod by GuiEditable(
        initValue = UpdateMethod.SequentialOnline(),
        description = "Training update method. SRN networks require Sequential online mode to properly handle temporal sequences by processing examples in order",
        typeMapProvider = UpdateMethod::srnTypeList,
        order = 3
    )

    override fun copy(): SRNTrainerConfig {
        return copyCurrentInto(SRNTrainerConfig()).also {
            it.updateType = updateType
        }
    }
}
