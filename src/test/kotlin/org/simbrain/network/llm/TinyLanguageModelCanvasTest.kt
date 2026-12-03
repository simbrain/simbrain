package org.simbrain.network.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.simbrain.network.compositor.DeckTile
import org.simbrain.network.core.Network
import org.simbrain.network.core.getNetworkXStream

class TinyLanguageModelCanvasTest {

    private fun canvasModel(numLayers: Int = 1) = TinyLanguageModel(TinyLmConfig(
        contextSize = 6, embedDim = 12, numHeads = 3, hiddenDim = 16, vocabSize = 5, numLayers = numLayers
    ))

    @Test
    fun `network updates run the forward pass on the current context`() {
        val net = Network()
        val teaching = canvasModel()
        runBlocking { net.addNetworkModel(teaching) }

        net.update()
        assertEquals(0f, teaching.model.probs.tensor[0, 0], 0f, "no context, no forward")

        teaching.setContext(intArrayOf(1, 2, 3))
        net.update()
        val distribution = teaching.nextTokenDistribution()
        assertEquals(5, distribution.size)
        assertTrue(distribution.sum() > 0.99 && distribution.sum() < 1.01)
        assertTrue(teaching.scene.tile("resid0").values.any { it != 0f }, "scene published")
    }

    @Test
    fun `trained weights survive a network round trip through xstream`() {
        val net = Network()
        val teaching = canvasModel(numLayers = 2)
        teaching.label = "TT"
        teaching.tokenLabels = arrayListOf("a", "b", "c", "d", "e")
        teaching.setCorpus(IntArray(30) { it % 5 }, IntArray(12) { it % 5 })
        teaching.scene.tile("resid0").x = 12.0
        teaching.scene.tile("resid0").y = 34.0
        val rejoinVertex = teaching.scene.opVertices.first { it.op.name == "layers.0.attn_residual" }
        rejoinVertex.x = 56.0
        rejoinVertex.y = 78.0
        teaching.learningRate = 0.005
        teaching.trainerConfig.computeAccuracy = false
        teaching.trainerConfig.testConfiguration.testFrequency = 3
        teaching.trainerConfig.stoppingCondition.useEarlyStopping = true
        teaching.setContext(intArrayOf(1, 2, 3, 4))
        val decks = teaching.scene.tiles.filterIsInstance<DeckTile>()
        decks[0].selectedSlice = 2
        decks[1].selectedSlice = 1
        teaching.scene.onHeadSelected!!.invoke(decks[1], 1)
        runBlocking { net.addNetworkModel(teaching) }

        repeat(5) { teaching.model.trainStep(intArrayOf(0, 1, 2, 3, 4, 0), intArrayOf(1, 2, 3, 4, 0, 1)) }
        teaching.gradientView = true
        val trainedWq = teaching.model.params.getValue("layers.0.attn.wq").tensor.toFloatArray()
        val trainedEmbed = teaching.model.params.getValue("embed.table").tensor.toFloatArray()

        val xml = getNetworkXStream().toXML(net)
        val restored = (getNetworkXStream().fromXML(xml) as Network).getModels<TinyLanguageModel>().first()

        assertEquals("TT", restored.label)
        assertEquals(6, restored.config.contextSize)
        assertEquals(3, restored.config.numHeads)
        assertEquals(listOf("a", "b", "c", "d", "e"), restored.tokenLabels)
        assertEquals(0.005, restored.learningRate)
        val restoredDecks = restored.scene.tiles.filterIsInstance<DeckTile>()
        assertEquals(2, restoredDecks[0].selectedSlice, "a pager flip lands in the save without a layout change")
        assertEquals(1, restoredDecks[1].selectedSlice, "each layer's deck keeps its own head")
        assertFalse(restored.gradientView, "gradients aren't saved, so the gradient view resets on load")
        assertFalse(restored.hasGradients)
        assertArrayEquals(intArrayOf(1, 2, 3, 4), restored.contextTokens)
        assertNotNull(restored.events, "transient events must be rebuilt")

        assertArrayEquals(trainedWq, restored.model.params.getValue("layers.0.attn.wq").tensor.toFloatArray(), 0f)
        assertArrayEquals(trainedEmbed, restored.model.params.getValue("embed.table").tensor.toFloatArray(), 0f)

        assertEquals(12.0, restored.scene.tile("resid0").x, 0.0, "saved tile layout applied to the rebuilt scene")
        val rejoin = restored.scene.opVertices.first { it.op.name == "layers.0.attn_residual" }
        assertEquals(56.0, rejoin.x, 0.0, "saved junction layout applied to the rebuilt scene")
        assertEquals(78.0, rejoin.y, 0.0)
        assertEquals(24, restored.trainer.trainingWindows.size, "corpus windows rebuilt from the restored corpus")
        assertEquals(6, restored.trainer.testingWindows.size)
        assertEquals(0.005f, restored.trainer.learningRate)
        assertFalse(restored.trainerConfig.computeAccuracy)
        assertEquals(3, restored.trainerConfig.testConfiguration.testFrequency)
        assertTrue(restored.trainerConfig.stoppingCondition.useEarlyStopping)
        assertSame(restored.trainerConfig, restored.trainer.config, "the rebuilt trainer reads the restored settings")

        restored.forwardContext()
        val original = teaching.also { it.forwardContext() }.nextTokenDistribution()
        assertArrayEquals(original, restored.nextTokenDistribution(), 1e-6,
            "the restored model must compute exactly what the saved one did")
    }

    @Test
    fun `micro-step driver walks a training window and returns to idle`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        var steps = 0
        assertNotNull(teaching.stepTrainingOp())
        steps++
        while (teaching.model.stepPhase != TinyLmModel.StepPhase.IDLE) {
            teaching.stepTrainingOp()
            steps++
        }
        assertEquals(2 * teaching.model.plan.ops.size, steps, "forward plus backward, one op each")
        assertTrue(teaching.trainer.trainingWindows.isNotEmpty())
    }

    @Test
    fun `training step is refused while a forward-only walk is mid-flight`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.setContext(intArrayOf(1, 2, 3))
        assertNotNull(teaching.stepInferenceOp())
        val cursor = teaching.model.plan.cursor
        assertNull(teaching.stepTrainingOp(), "mid-forward walk must not arm a training step")
        assertEquals(cursor, teaching.model.plan.cursor)
        assertTrue(teaching.stepWalkInProgress)
        teaching.finishStepWalk()
        assertFalse(teaching.stepWalkInProgress)
        assertEquals(0, teaching.model.plan.cursor)
        assertNotNull(teaching.stepTrainingOp(), "training walk arms once the forward walk is done")
    }

    @Test
    fun `step status narrates the walk's data source and op progress`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.setContext(intArrayOf(1, 2, 3))
        assertNull(teaching.stepStatusText(), "at rest on the context there is nothing to narrate")

        val opCount = teaching.model.plan.ops.size
        teaching.stepInferenceOp()
        assertEquals("context — forward op 2/$opCount", teaching.stepStatusText())
        teaching.finishStepWalk()
        assertNull(teaching.stepStatusText(), "a finished forward walk leaves the context showing")

        teaching.stepTrainingOp()
        assertEquals("training window 1/14 — forward op 2/$opCount", teaching.stepStatusText())
        while (teaching.model.stepPhase == TinyLmModel.StepPhase.FORWARD) teaching.stepTrainingOp()
        assertEquals("training window 1/14 — backward op 1/$opCount", teaching.stepStatusText())
        teaching.finishStepWalk()
        assertEquals("training window 1/14 — trained, weights updated", teaching.stepStatusText(),
            "the label persists while the tiles still show the training window")

        teaching.forwardContext()
        assertNull(teaching.stepStatusText(), "a context forward pass reclaims the display")
    }

    @Test
    fun `a workspace iteration completes a walk in progress instead of skipping`() {
        val net = Network()
        val teaching = canvasModel()
        runBlocking { net.addNetworkModel(teaching) }
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.setContext(intArrayOf(1, 2, 3))

        teaching.stepTrainingOp()
        net.update()
        assertFalse(teaching.stepWalkInProgress, "the iteration finishes the walk to the clean boundary")
        assertEquals("training window 1/14 — trained, weights updated", teaching.stepStatusText())
        assertNull(teaching.tokenProbabilitySnapshot, "finishing the walk is the whole iteration — no generation")

        net.update()
        assertNull(teaching.stepStatusText(), "generation resumes and reclaims the display")
        assertNotNull(teaching.tokenProbabilitySnapshot)
    }

    @Test
    fun `training walk status shows the window text and its continuation target`() {
        val teaching = canvasModel()
        teaching.tokenLabels = arrayListOf("a", "b", "c", "d", "e")
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.stepTrainingOp()
        val status = teaching.stepStatusText()
        assertNotNull(status)
        assertTrue(status!!.startsWith("training window 1/14 “a b c d e a” → “b” — forward op 2/"), status)
    }

    @Test
    fun `gradient view auto-enables for the backward half and reverts when the context returns`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.setContext(intArrayOf(1, 2, 3))
        assertFalse(teaching.gradientView)

        assertFalse(teaching.hasGradients, "no backward pass has run yet")
        teaching.stepTrainingOp()
        assertFalse(teaching.gradientView, "the forward half shows forward values")
        assertFalse(teaching.hasGradients, "the forward half hasn't written gradients yet")
        while (teaching.model.stepPhase == TinyLmModel.StepPhase.FORWARD) teaching.stepTrainingOp()
        assertTrue(teaching.gradientView, "the backward half swaps to gradients")
        assertTrue(teaching.hasGradients)
        teaching.finishStepWalk()
        assertTrue(teaching.gradientView, "the finished walk's gradients stay up for inspection")

        teaching.forwardContext()
        assertFalse(teaching.gradientView, "the context forward pass restores the user's setting")
    }

    @Test
    fun `refused steps explain themselves through the step refused event`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        val refusals = mutableListOf<TinyLanguageModel.StepRefusal>()
        teaching.events.stepRefused.on(Dispatchers.Unconfined) { refusals.add(it) }

        teaching.stepInferenceOp()
        assertEquals(TinyLanguageModel.StepRefusal.EMPTY_CONTEXT, refusals.last())

        teaching.finishStepWalk()
        assertEquals(TinyLanguageModel.StepRefusal.NO_WALK_IN_PROGRESS, refusals.last())

        teaching.setContext(intArrayOf(1, 2, 3))
        assertNotNull(teaching.stepInferenceOp())
        teaching.stepTrainingOp()
        assertEquals(TinyLanguageModel.StepRefusal.FORWARD_WALK_IN_PROGRESS, refusals.last())

        teaching.finishStepWalk()
        assertNotNull(teaching.stepTrainingOp())
        teaching.stepInferenceOp()
        assertEquals(TinyLanguageModel.StepRefusal.TRAINING_WALK_IN_PROGRESS, refusals.last())
        assertEquals(4, refusals.size, "successful steps fire nothing")
    }

    @Test
    fun `op steps refuse with trainer running and resume after stop`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.setContext(intArrayOf(1, 2, 3))
        val refusals = mutableListOf<TinyLanguageModel.StepRefusal>()
        teaching.events.stepRefused.on(Dispatchers.Unconfined) { refusals.add(it) }

        runBlocking { withTimeout(30_000) { teaching.trainer.startTraining() } }
        assertTrue(teaching.trainer.isRunning)
        assertNull(teaching.stepTrainingOp())
        assertNull(teaching.stepInferenceOp())
        assertEquals(
            listOf(TinyLanguageModel.StepRefusal.TRAINER_RUNNING, TinyLanguageModel.StepRefusal.TRAINER_RUNNING),
            refusals.takeLast(2)
        )

        runBlocking { withTimeout(30_000) { teaching.trainer.stopTraining() } }
        assertFalse(teaching.trainer.isRunning)
        assertNotNull(teaching.stepTrainingOp())
        teaching.finishStepWalk()
    }

    @Test
    fun `training walk points the lens at the final window row`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.setContext(intArrayOf(1, 2))
        teaching.forwardContext()
        assertEquals(1, teaching.scene.lens!!.sourceRow, "context forward reads the last context row")

        assertNotNull(teaching.stepTrainingOp())
        assertEquals(5, teaching.scene.lens!!.sourceRow, "training walk reads the window's final row")
        teaching.finishStepWalk()
    }

    @Test
    fun `a new model publishes its weights before any forward pass`() {
        val teaching = canvasModel()
        assertTrue(teaching.scene.tile("layers.0.attn.wq").values.any { it != 0f }, "weights shown")
        assertTrue(teaching.scene.tile("resid0").values.all { it == 0f }, "no activations yet")
        assertTrue(teaching.scene.lens!!.readings.all { it.tokenId == -1 }, "lens blank until a pass")
    }

    @Test
    fun `clearing the window blanks activations but keeps weights`() {
        val net = Network()
        val teaching = canvasModel()
        runBlocking { net.addNetworkModel(teaching) }
        teaching.setContext(intArrayOf(1, 2, 3))
        net.update()
        val weights = teaching.model.params.getValue("layers.0.attn.wq").tensor.toFloatArray()

        teaching.clearWindow()

        assertEquals(0, teaching.contextTokens.size)
        assertTrue(teaching.model.plan.port("resid0").tensor.toFloatArray().all { it == 0f })
        assertTrue(teaching.scene.tile("resid0").values.all { it == 0f }, "scene republished")
        assertNull(teaching.tokenProbabilitySnapshot)
        assertTrue(teaching.scene.lens!!.readings.all { it.tokenId == -1 })
        assertArrayEquals(weights, teaching.model.params.getValue("layers.0.attn.wq").tensor.toFloatArray())
        assertTrue(teaching.scene.tile("layers.0.attn.wq").values.any { it != 0f }, "weights still shown")
    }

    @Test
    fun `weight satellites stay put under drag while activation tiles move`() {
        val teaching = canvasModel()
        val scene = teaching.scene
        assertTrue(scene.satellites.isNotEmpty())
        assertTrue(scene.satellites.none { scene.isMovable(it.tile) })
        assertTrue(scene.isMovable(scene.tile("resid0")))
    }

    @Test
    fun `resetting the weights starts over on the same trainer and shows the new weights`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.setContext(intArrayOf(1, 2, 3))
        val trainer = teaching.trainer
        runBlocking { withTimeout(30_000) { repeat(3) { trainer.trainOnce() } } }
        teaching.forwardContext()
        teaching.gradientView = true
        val trained = teaching.model.params.getValue("embed.table").tensor.toFloatArray()
        val trainedDistribution = teaching.nextTokenDistribution()

        runBlocking { withTimeout(30_000) { teaching.resetWeights() } }

        assertSame(trainer, teaching.trainer, "an open training dialog keeps listening to the same trainer")
        assertEquals(0, trainer.iteration)
        assertFalse(trained.contentEquals(teaching.model.params.getValue("embed.table").tensor.toFloatArray()))
        assertFalse(teaching.gradientView, "the gradients shown belonged to the old weights")
        assertFalse(teaching.hasGradients)
        assertFalse(trainedDistribution.contentEquals(teaching.nextTokenDistribution()),
            "the diagram shows a pass over the context with the new weights")
    }

    @Test
    fun `resetting the weights blanks the next-token probabilities the old weights produced`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.setContext(intArrayOf(1, 2, 3))
        teaching.step()
        assertNotNull(teaching.tokenProbabilitySnapshot)

        runBlocking { withTimeout(30_000) { teaching.resetWeights() } }

        assertNull(teaching.tokenProbabilitySnapshot)
    }

    @Test
    fun `resetting the weights finishes a walk in progress first`() {
        val teaching = canvasModel()
        teaching.setCorpus(IntArray(20) { it % 5 })
        teaching.stepTrainingOp()
        assertTrue(teaching.stepWalkInProgress)

        runBlocking { withTimeout(30_000) { teaching.resetWeights() } }

        assertFalse(teaching.stepWalkInProgress)
        assertEquals(0, teaching.trainer.iteration)
        assertNotNull(teaching.stepTrainingOp(), "a new walk starts on the new weights")
    }
}
