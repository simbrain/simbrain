/**
 * What the training dialogs' shared run controls need from a trainer that works in iterations: step, run and stop
 * it, re-initialize what it trains, and read its progress. The trainers that implement it share no other code.
 */
package org.simbrain.network.trainers

import org.simbrain.network.events.TrainerEvents

interface IterativeTrainer {

    val events: TrainerEvents

    /** Iterations trained so far. Setting it to zero also resets the optimizer and reports the reset. */
    var iteration: Int

    val isRunning: Boolean

    val lastTrainingError: Double

    val lastTrainingAccuracy: Double?

    val lastTestingAccuracy: Double?

    val lastEffectiveStepSize: Double?

    suspend fun startTraining()

    suspend fun stopTraining()

    suspend fun trainOnce()

    /** Re-initializes the trained parameters and the optimizer's state, between iterations if training is running. */
    suspend fun randomize()
}
