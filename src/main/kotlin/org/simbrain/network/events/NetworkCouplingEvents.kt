package org.simbrain.network.events

/**
 * See [org.simbrain.util.FlowEvents]
 */
class NetworkCouplingEvents : NetworkModelEvents() {

    /** What is sent, where it goes, or the transforms between changed. */
    val routeChanged = NoArgEvent()

    /** The coupling was turned on or off. */
    val enabledChanged = NoArgEvent()

    /** The coupling started or stopped failing to carry its value. */
    val failureChanged = NoArgEvent()
}
