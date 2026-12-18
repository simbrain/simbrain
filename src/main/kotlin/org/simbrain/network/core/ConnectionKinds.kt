/**
 * What can be connected to what. Each [ConnectionKind] is one way of connecting a source to a target, and says which
 * models it can join and, for what it can't, why not. The Connect menu, the connection keys of a network window, and
 * the `connect` command of the command line all ask these, so that they allow the same things.
 *
 * These rules are about choosing what to connect. How a connection is then made, such as by which connection strategy,
 * is up to who asked. Connections between tensor layers are not here, since they are made along with the layer they
 * lead to; see [attachedModelTypes].
 */
package org.simbrain.network.core

import org.simbrain.network.updaterules.interfaces.MembranePotentialProvider

/**
 * @param E what this kind of connection has at each end
 * @param label what the connection is called, with its article, as in "a weight matrix"
 * @param endsLabel what it joins, in the plural
 * @param endsFor the ends a model stands for, such as a neuron collection for each of its neurons. Empty if the model
 * can't be connected this way
 * @param unsuitable why a source and target can't be joined although each could be an end, or null if they can
 * @param isJoined whether a source and target are already connected this way, for kinds that join a pair only once
 */
class ConnectionKind<E : NetworkModel>(
    val label: String,
    val endsLabel: String,
    private val endsFor: (NetworkModel) -> List<E>,
    private val unsuitable: (source: E, target: E) -> String? = { _, _ -> null },
    private val isJoined: (source: E, target: E) -> Boolean = { _, _ -> false }
) {

    /** The ends that [models] stand for, each once. */
    fun endsIn(models: Collection<NetworkModel>): List<E> = models.flatMap(endsFor).distinct()

    /** Whether there is something to connect this way on both sides, even if it is already connected. */
    fun joins(sources: Collection<NetworkModel>, targets: Collection<NetworkModel>): Boolean =
        sources.any { endsFor(it).isNotEmpty() } && targets.any { endsFor(it).isNotEmpty() }

    private fun pairs(sources: Collection<NetworkModel>, targets: Collection<NetworkModel>): Sequence<Pair<E, E>> {
        val targetEnds = endsIn(targets)
        return endsIn(sources).asSequence().flatMap { source -> targetEnds.asSequence().map { source to it } }
    }

    /** Every source and target that can be connected this way and are not yet. */
    fun openPairs(sources: Collection<NetworkModel>, targets: Collection<NetworkModel>): List<Pair<E, E>> =
        pairs(sources, targets).filter { (s, t) -> unsuitable(s, t) == null && !isJoined(s, t) }.toList()

    /** Why nothing in [sources] can be connected to anything in [targets] this way, or null if something can. */
    fun problem(sources: Collection<NetworkModel>, targets: Collection<NetworkModel>): String? {
        if (!joins(sources, targets)) return "select source and target $endsLabel"
        var reason: String? = null
        for ((source, target) in pairs(sources, targets)) {
            val unsuitable = unsuitable(source, target)
            if (unsuitable == null && !isJoined(source, target)) return null
            reason = reason ?: unsuitable
        }
        return reason ?: "already connected by $label"
    }
}

/** Synapses between single neurons. Neurons already connected are not checked for, since the network turns them down. */
val synapseConnection = ConnectionKind(
    "a synapse", "neurons or neuron groups",
    endsFor = {
        when (it) {
            is Neuron -> listOf(it)
            is NeuronCollection -> it.neuronList
            else -> emptyList()
        }
    }
)

val weightMatrixConnection = ConnectionKind(
    "a weight matrix", "neuron groups, neuron arrays, or activation sequences",
    endsFor = { listOfNotNull(it as? Layer) },
    isJoined = { source, target -> source.outgoingConnectors.any { it is WeightMatrix && it.target === target } }
)

val synapseGroupConnection = ConnectionKind(
    "a synapse group", "neuron groups",
    endsFor = { listOfNotNull(it as? NeuronCollection) },
    isJoined = { source, target -> source.outgoingSg.any { it.target === target } }
)

val gapJunctionConnection = ConnectionKind(
    "a gap junction", "neurons",
    endsFor = { listOfNotNull(it as? Neuron) },
    unsuitable = { a, b ->
        when {
            a === b -> "a gap junction joins two different neurons"
            a.updateRule !is MembranePotentialProvider || b.updateRule !is MembranePotentialProvider ->
                "both neuron update rules must expose a membrane potential"
            else -> null
        }
    },
    isJoined = { a, b -> a.gapJunctions.any { it.connects(a, b) } }
)

/**
 * The kinds that connect without being asked for by name, in the order they are tried: layers are joined as wholes
 * where both sides have one, and neuron by neuron otherwise.
 */
val defaultConnections: List<ConnectionKind<*>> = listOf(weightMatrixConnection, synapseConnection)
