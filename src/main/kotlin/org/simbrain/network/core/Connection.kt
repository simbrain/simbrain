/**
 * Superclass for models that join two other models one to one, such as a [Synapse] or a [GapJunction] between two
 * neurons. It owns what they share: being hooked to both ends while in a network, unhooked when deleted, and hooked
 * again when a deletion is undone. How strongly a connection acts, and what passes through it, is up to each kind.
 *
 * A [Connector] between layers has its own hierarchy.
 */
package org.simbrain.network.core

import org.simbrain.util.UserParameter
import org.simbrain.util.propertyeditor.EditableObject

abstract class Connection : NetworkModel(), EditableObject {

    /**
     * The models this joins. Where the connection has a direction, the source comes first.
     */
    abstract val endpoints: List<NetworkModel>

    @UserParameter(
        label = "Enabled",
        description = "If disabled, nothing passes through this connection.",
        order = 6
    )
    open var isEnabled: Boolean = true

    /**
     * Hook this to its [endpoints], so that they know of it.
     */
    protected abstract fun attach()

    /**
     * Unhook this from its [endpoints].
     */
    protected abstract fun detach()

    override suspend fun delete(): List<NetworkModel> {
        detach()
        events.deleted.fire(this)
        return listOf(this)
    }

    override suspend fun afterRestore(context: Any?) {
        attach()
    }
}
