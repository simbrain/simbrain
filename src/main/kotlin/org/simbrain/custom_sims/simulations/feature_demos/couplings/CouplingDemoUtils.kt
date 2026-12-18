/** Shared pieces of the coupling demos. */
package org.simbrain.custom_sims.simulations.feature_demos.couplings

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.simbrain.workspace.Workspace

private val updateLock = Mutex()

/**
 * Run one workspace update when the workspace is stopped, so a control's effect shows without pressing play.
 * Controls can call this many times at once, as when a slider is dragged, so updates are taken one at a time and
 * each sees whether the workspace is running only once the previous one has finished.
 */
suspend fun Workspace.updateIfStopped() {
    updateLock.withLock {
        if (!updater.isRunning) iterateSuspend(1)
    }
}
