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
import org.simbrain.workspace.AttributeContainer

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

    /** Whether [sources] and [targets] have ends this kind could join and every such pair already is joined. */
    fun allJoined(sources: Collection<NetworkModel>, targets: Collection<NetworkModel>): Boolean {
        val suitable = pairs(sources, targets).filter { (s, t) -> unsuitable(s, t) == null }
        return suitable.any() && suitable.all { (s, t) -> isJoined(s, t) }
    }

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
 * Couplings from any object to any other that can receive something the first sends, as the network now is: a pair
 * that a coupling already joins in that direction is not joined again. Ask for this again once the network changes.
 */
fun couplingConnection(network: Network): ConnectionKind<NetworkModel> {
    val coupled = network.getModels<NetworkCoupling>().mapTo(HashSet()) { it.source to it.target }
    return ConnectionKind(
        "a coupling", "objects",
        endsFor = { listOfNotNull(it.takeIf { it is AttributeContainer }) },
        unsuitable = { source, target ->
            if (network.holdsInGroup(source) || network.holdsInGroup(target)) {
                "a synapse inside a synapse group can't be coupled by itself"
            } else {
                NetworkCoupling.routeProblem(source, target)
            }
        },
        isJoined = { source, target -> (source to target) in coupled }
    )
}

/**
 * Whether [model] is a synapse that belongs to one of this network's synapse groups rather than to the network. Such
 * a synapse has a place on the canvas only while its group shows its synapses, so a coupling to it can't be drawn.
 */
fun Network.holdsInGroup(model: NetworkModel): Boolean = model is Synapse && model !in freeSynapses

/**
 * What of [models] a coupling is made from or to: everything but the connections among them, or the connections if
 * there is nothing else. Selecting neurons with a lasso also selects the synapses between them, and it is then the
 * neurons that are meant. A neuron collection given along with its own neurons stands for them, so that their
 * activity is not sent twice.
 */
fun couplingEnds(models: Collection<NetworkModel>): List<NetworkModel> {
    val standing = models.filter { it !is Connection && it !is Connector && it !is SynapseGroup }
    if (standing.isEmpty()) return models.toList()
    val collected = standing.filterIsInstance<NeuronCollection>().flatMapTo(HashSet<NetworkModel>()) { it.neuronList }
    return standing.filter { it !in collected }
}

/** The pairs a coupling can be made between, from one of [sources] to one of [targets], and has not been. */
fun Network.openCouplingPairs(
    sources: Collection<NetworkModel>,
    targets: Collection<NetworkModel>
): List<Pair<NetworkModel, NetworkModel>> =
    couplingConnection(this).openPairs(couplingEnds(sources), couplingEnds(targets))

/** Why no coupling can be made from anything in [sources] to anything in [targets], or null if one can. */
fun Network.couplingProblem(sources: Collection<NetworkModel>, targets: Collection<NetworkModel>): String? =
    couplingConnection(this).problem(couplingEnds(sources), couplingEnds(targets))

/**
 * The kinds that connect without being asked for by name, in the order they are tried: layers are joined as wholes
 * where both sides have one, and neuron by neuron otherwise.
 */
val defaultConnections: List<ConnectionKind<*>> = listOf(weightMatrixConnection, synapseConnection)
