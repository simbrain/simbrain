package org.simbrain.network.llm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.tensor.op.GradientCheck
import org.simbrain.network.tensor.op.Tape
import org.simbrain.network.tensor.op.Gradients

class TinyLanguageModelTest {

    @Test
    fun `setting learningRate propagates to the trainer`() {
        val teaching = TinyLanguageModel(TinyLmConfig(
            contextSize = 4, embedDim = 8, numHeads = 2, hiddenDim = 10, vocabSize = 9, numLayers = 1
        ))
        teaching.learningRate = 0.02
        assertEquals(0.02f, teaching.trainer.learningRate, "the headless option path sets only the property")
    }

    @Test
    fun `whole plan is trainable and analytic gradients match finite differences`() {
        val model = TinyLmModel(TinyLmConfig(
            contextSize = 4, embedDim = 8, numHeads = 2, hiddenDim = 10, vocabSize = 9, numLayers = 2
        ))
        assertTrue(model.plan.trainable, "every op on the loss path must have a VJP")

        model.setSample(intArrayOf(1, 7, 3, 2), intArrayOf(7, 3, 2, 8))
        val tape = Tape()
        val grads = Gradients()
        model.plan.forward(tape)
        tape.backward(model.loss, grads)

        val lossValue = { model.plan.forward(); model.loss.tensor.data.get(0) }
        val checked = listOf(
            "embed.table", "embed.pos",
            "layers.0.attn.wq", "layers.0.attn.wo", "layers.0.attn.norm.gamma",
            "layers.1.attn.wk", "layers.1.mlp.w1", "layers.1.mlp.b2", "layers.1.mlp.norm.beta",
            "final_norm.gamma", "unembed.weight",
        )
        for (name in checked) {
            val port = model.params.getValue(name)
            val worst = GradientCheck.maxRelativeError(port.tensor, grads.of(port.tensor), samples = 16, loss = lossValue)
            assertTrue(worst < 2e-2f, "gradient of $name off by $worst relative")
        }
    }

    @Test
    fun `model overfits a tiny cyclic corpus and predicts its continuation`() {
        val config = TinyLmConfig(
            contextSize = 6, embedDim = 12, numHeads = 3, hiddenDim = 16, vocabSize = 5, numLayers = 1
        )
        val model = TinyLmModel(config, seed = 7L)

        val corpus = IntArray(40) { it % 5 }
        val windows = (0 until corpus.size - config.contextSize).map { start ->
            val tokens = corpus.copyOfRange(start, start + config.contextSize)
            val targets = corpus.copyOfRange(start + 1, start + config.contextSize + 1)
            tokens to targets
        }

        var firstEpochLoss = 0f
        var lastEpochLoss = 0f
        repeat(60) { epoch ->
            var epochLoss = 0f
            for ((tokens, targets) in windows) {
                epochLoss += model.trainStep(tokens, targets)
            }
            if (epoch == 0) firstEpochLoss = epochLoss
            lastEpochLoss = epochLoss
        }
        assertTrue(lastEpochLoss < 0.1f * firstEpochLoss,
            "loss did not fall: $firstEpochLoss -> $lastEpochLoss")

        model.setSample(intArrayOf(2, 3, 4, 0, 1, 2))
        model.forward()
        for (position in 0 until config.contextSize) {
            val distribution = model.distributionAt(position)
            val predicted = distribution.indices.maxBy { distribution[it] }
            assertEquals((position + 3) % 5, predicted, "wrong next token at position $position")
        }
    }

    @Test
    fun `stepped train step walks forward then backward then applies the optimizer`() {
        val model = TinyLmModel(TinyLmConfig(
            contextSize = 4, embedDim = 8, numHeads = 2, hiddenDim = 8, vocabSize = 6, numLayers = 1
        ))
        val opCount = model.plan.ops.size
        val weightBefore = model.params.getValue("layers.0.attn.wq").tensor.toFloatArray()

        model.beginSteppedTrainStep(intArrayOf(1, 2, 3, 4), intArrayOf(2, 3, 4, 5))
        assertEquals(TinyLmModel.StepPhase.FORWARD, model.stepPhase)

        val forwardOps = mutableListOf<String>()
        while (model.stepPhase == TinyLmModel.StepPhase.FORWARD) {
            assertEquals(model.nextOp()!!.name, model.plan.ops[model.plan.cursor].name)
            forwardOps.add(model.stepOp().name)
        }
        assertEquals(opCount, forwardOps.size)
        assertEquals("cross_entropy", forwardOps.last())
        assertTrue(model.loss.tensor.data.get(0) > 0f, "forward completion produced a loss")

        val backwardOps = mutableListOf<String>()
        while (model.stepPhase == TinyLmModel.StepPhase.BACKWARD) {
            backwardOps.add(model.stepOp().name)
        }
        assertEquals(forwardOps.reversed(), backwardOps, "backward visits the same ops in reverse")
        assertEquals(TinyLmModel.StepPhase.IDLE, model.stepPhase)
        assertTrue(!weightBefore.contentEquals(model.params.getValue("layers.0.attn.wq").tensor.toFloatArray()),
            "completing the walk applied the Adam update")
    }

    @Test
    fun `stepped and atomic train steps produce the same loss trajectory`() {
        val config = TinyLmConfig(
            contextSize = 4, embedDim = 8, numHeads = 2, hiddenDim = 8, vocabSize = 6, numLayers = 1
        )
        val tokens = intArrayOf(1, 2, 3, 4)
        val targets = intArrayOf(2, 3, 4, 5)

        val atomic = TinyLmModel(config, seed = 11L)
        val atomicLosses = (0 until 3).map { atomic.trainStep(tokens, targets) }

        val stepped = TinyLmModel(config, seed = 11L)
        val steppedLosses = (0 until 3).map {
            stepped.beginSteppedTrainStep(tokens, targets)
            while (stepped.stepPhase != TinyLmModel.StepPhase.IDLE) stepped.stepOp()
            stepped.loss.tensor.data.get(0)
        }
        assertEquals(atomicLosses, steppedLosses)
    }

    @Test
    fun `short contexts pad with unsupervised positions and still produce a finite loss`() {
        val model = TinyLmModel(TinyLmConfig(
            contextSize = 8, embedDim = 8, numHeads = 2, hiddenDim = 8, vocabSize = 6, numLayers = 1
        ))
        model.setSample(intArrayOf(1, 2), intArrayOf(2, 3))
        val loss = model.forward()
        assertTrue(loss.isFinite() && loss > 0f, "loss $loss")
        val tail = model.distributionAt(7)
        assertTrue(tail.all { it.isFinite() }, "padded position distribution must stay finite")
    }

    @Test
    fun `reinitializing from the construction seed gives back a new model's parameters`() {
        val config = TinyLmConfig(contextSize = 4, embedDim = 8, numHeads = 2, hiddenDim = 10, vocabSize = 9, numLayers = 2)
        val model = TinyLmModel(config, seed = 11L)
        val fresh = TinyLmModel(config, seed = 11L)
        repeat(5) { model.trainStep(intArrayOf(1, 7, 3, 2), intArrayOf(7, 3, 2, 8)) }
        assertTrue(model.params.any { (name, port) ->
            !port.tensor.toFloatArray().contentEquals(fresh.params.getValue(name).tensor.toFloatArray())
        }, "training must have moved the parameters for this to test anything")

        model.reinitialize(11L)

        model.params.forEach { (name, port) ->
            assertTrue(
                port.tensor.toFloatArray().contentEquals(fresh.params.getValue(name).tensor.toFloatArray()),
                "$name is redrawn the way construction draws it"
            )
        }
        assertEquals(0, model.adam.timestep)
        assertTrue(!model.gradientsComputed)

        model.reinitialize(12L)
        assertTrue(!model.params.getValue("embed.table").tensor.toFloatArray()
            .contentEquals(fresh.params.getValue("embed.table").tensor.toFloatArray()), "another seed, other weights")
        assertTrue(model.params.getValue("final_norm.gamma").tensor.toFloatArray().all { it == 1f })
        assertTrue(model.params.getValue("layers.0.mlp.b1").tensor.toFloatArray().all { it == 0f })
    }
}
