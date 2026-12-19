/**
 * Delete and undelete support for undo in the network panel. [UndeleteContext] snapshots the parent relationships of
 * models about to be deleted and restores them afterwards, re-creating canvas nodes in an order the panel can honor:
 * connectors after every other model, since their node creation waits for their endpoints' nodes.
 *
 * [Network.deleteModels] is used quite a bit because undo/redo often involves deleting models.
 *
 * [deleteWithUndo], [addWithUndo], and [recordAddition] put a deletion or an addition on the panel's undo stack. They
 * are what anything that removes or adds models uses to stay on one stack, whether it is a dialog of the panel or
 * something outside it, such as the command line.
 *
 * Also see [NetworkModel.afterRestore]
 */
package org.simbrain.network.gui

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import org.simbrain.network.core.*
import org.simbrain.network.gui.nodes.*
import org.simbrain.network.subnetworks.Subnetwork
import org.simbrain.network.trainers.SupervisedModel

class UndeleteContext(val networkPanel: NetworkPanel, modelsToDelete: List<NetworkModel>) {

    private val network = networkPanel.network
    private val modelNodeMap get() = networkPanel.modelNodeMap

    private val modelsToDelete = modelsToDelete.sortedBy { updatingOrder(it) }

    // Snapshot the parent maps of every subnetwork in the network, not just the ones being deleted.
    // Deleting a single internal child (e.g. one neuron in a subnetwork's NeuronCollection, or one
    // synapse in its SynapseGroup) records the child->container link only in that subnetwork's own
    // childToParentMap. If that map is not snapshotted, restore cannot find the child's parent, treats
    // it as a free top-level model, and re-adds it incorrectly (which also deadlocks node creation).
    private val subnetworks: List<Subnetwork> = buildList {
        fun collect(subnet: Subnetwork) {
            add(subnet)
            subnet.modelList.all.filterIsInstance<Subnetwork>().forEach { collect(it) }
        }
        network.getModels<Subnetwork>().forEach { collect(it) }
    }

    // Snapshot of deleted objects and their relationships, which can be used to reconstruct a
    // prior state of the network
    private val childToParentMaps = listOf(network.childToParentMap) + subnetworks.map { it.childToParentMap }
    private val childToParentMapsSnapshots = childToParentMaps.map { it.toMap() }
    private fun restoreMapSnapshot() {
        childToParentMaps.zip(childToParentMapsSnapshots).forEach { (map, snapshot) ->
            map.clear()
            map.putAll(snapshot)
        }
    }

    // When undoing deletion of a group, its children must be re-added. Neurons of a NeuronCollection are not passed
    // here: restoreCollectionNeurons re-adds them as a batch first.
    context(networkPanel: NetworkPanel)
    private suspend fun reAddToGroup(model: NetworkModel) {
        when (val parent = childToParentMaps.firstNotNullOfOrNull { it[model] }) {
            is SynapseGroup -> {
                (model as? Synapse)?.let { synapse ->
                    parent.restoreSynapse(synapse)
                    // Restoring synapses changes the group's size; recompute its expanded/collapsed state.
                    // A flip to collapsed fires visibilityChanged, whose reconcile removes any loose nodes.
                    parent.refreshVisibility()
                    // Recreate a loose SynapseNode only when the group is expanded AND its node and both
                    // endpoint nodes are already live. Gating with non-blocking peeks avoids two hazards
                    // during a full-subnetwork redo: a stale group node left by an in-flight async removal
                    // must not spawn synapse nodes (the group rebuilds via createNode(subnetwork)), and
                    // createNode(synapse) must never block on an endpoint recreated later in this restore.
                    if (parent.displaySynapses &&
                        modelNodeMap.peek(parent) != null &&
                        modelNodeMap.peek(synapse.source) != null &&
                        modelNodeMap.peek(synapse.target) != null
                    ) {
                        networkPanel.createNode(synapse)
                        synapse.isVisible = parent.displaySynapses
                    }
                }
            }

            is Subnetwork -> {
                parent.modelList.add(model)
                // Deleting a subnetwork deletes its neurons individually, which empties any
                // NeuronCollection's neuronList. Restore that membership so the subnetwork's
                // collections (and their update logic and node grouping) work after redo. The
                // collection's own per-neuron deletion listener persists, so a plain add (rather
                // than addNeuron) avoids registering a duplicate listener.
                val collection = (model as? Neuron)?.let { parent.childToParentMap[it] as? NeuronCollection }
                if (collection != null && model !in collection.neuronList) {
                    collection.neuronList.add(model)
                }
                // Re-create the node if its asynchronous, debounced removal already landed (getImmediately
                // returns null once it has), then attach it to the right container node. Without this a
                // restored internal model (e.g. a neuron array in a feedforward) comes back as a model but
                // stays invisible on the canvas. A connector's createNode waits for its endpoints' nodes,
                // which is why restore re-adds connectors only after every other model; for any other type
                // fall back to re-attaching an already-live node.
                if (collection != null) {
                    modelNodeMap.getImmediately<NeuronCollectionNode>(collection)?.let { collectionNode ->
                        val neuronNode = modelNodeMap.getImmediately<NeuronNode>(model) ?: networkPanel.createNode(model as Neuron)
                        collectionNode.addNeuronNodes(listOf(neuronNode))
                    }
                } else {
                    // Non-blocking peeks: restore must not stall up to 1s awaiting a pending node. The
                    // subnetwork node is already live for a surviving subnetwork (skip the attach if not),
                    // and the model's own node was removed on delete, so peek returns null and we recreate
                    // it below (createNode also completes any pending waiter on that model's node).
                    (modelNodeMap.peek(parent) as? SubnetworkNode)?.let { subnetworkNode ->
                        val screenElement = modelNodeMap.peek(model) ?: when (model) {
                            is NeuronArray -> networkPanel.createNode(model)
                            is NeuronCollection -> networkPanel.createNode(model)
                            is TensorLayer -> networkPanel.createNode(model)
                            is TensorConnector -> networkPanel.createNode(model)
                            is FlattenConnector -> networkPanel.createNode(model)
                            is Connector -> networkPanel.createNode(model)
                            // A SynapseGroup restored into a surviving subnetwork has live endpoint
                            // collections, so createNode(SynapseGroup) (which below the visibility
                            // threshold builds its synapse nodes) does not block on a recreated endpoint.
                            is SynapseGroup -> networkPanel.createNode(model)
                            else -> null
                        }
                        screenElement?.let { subnetworkNode.addNode(it) }
                    }
                }
            }

            is SupervisedModel -> {
                // Not awaited here: a connector's node creation waits for its endpoint layers' nodes, and
                // the layers may come later in this same loop, so all the children's adds are awaited
                // together in restore once every one of them has been issued.
                network.addNetworkModelAsync(model, usePlacementManager = false, useAutoAssignedId = false)
                    ?.let { pendingChildAdds += it }
                // A surviving overlay node re-attaches the child once its node exists; a rebuilt overlay
                // node re-attaches everything itself through createNode(SupervisedModel).
                (modelNodeMap.peek(parent) as? SupervisedModelNode)?.let { pendingChildAttaches += it to model }
            }
        }
    }

    private val pendingChildAdds = mutableListOf<Deferred<Unit>>()

    private val pendingChildAttaches = mutableListOf<Pair<SupervisedModelNode, NetworkModel>>()

    private fun hasNoParent(model: NetworkModel): Boolean {
        return childToParentMaps.none { it.containsKey(model) }
    }

    private fun immediateParent(model: NetworkModel): NetworkModel? =
        childToParentMaps.firstNotNullOfOrNull { it[model] }

    /**
     * Re-adds neurons that belonged to a [NeuronCollection] as one concurrent batch, then restores their
     * membership and node grouping per collection in their original order. Awaiting each add in turn (as
     * [reAddToGroup] does for other models) made undoing a bulk delete wait on the EDT's node creation once
     * per neuron.
     */
    context(networkPanel: NetworkPanel)
    private suspend fun restoreCollectionNeurons(neurons: List<Neuron>) {
        if (neurons.isEmpty()) return
        network.addNetworkModelsAsync(neurons, usePlacementManager = false, useAutoAssignedId = false).awaitAll()
        neurons.groupBy { immediateParent(it) as NeuronCollection }.forEach { (collection, members) ->
            members.forEach { collection.restoreNeuron(it) }
            (modelNodeMap.peek(collection) as? NeuronCollectionNode)?.let { collectionNode ->
                collectionNode.addNeuronNodes(members.map { (modelNodeMap.peek(it) as? NeuronNode) ?: networkPanel.createNode(it) })
            }
        }
    }

    context(networkPanel: NetworkPanel)
    suspend fun restore(deletedModels: List<NetworkModel>) {
        restoreMapSnapshot()
        // Node removal on delete is asynchronous and debounced, so a redo running back-to-back with undo
        // can find the deleted models still carrying their old nodes (mapped and on the canvas). Node
        // recreation below reuses mapped nodes (getImmediately ?: createNode); reusing a node whose
        // removal is still pending leaves the model with no canvas node once that removal finally lands.
        // Proactively drop those stale nodes so recreation starts from a clean slate; the pending async
        // removal then resolves to an identity-safe no-op.
        val staleNodes = deletedModels.mapNotNull { model -> modelNodeMap.peek(model)?.let { model to it } }
        if (staleNodes.isNotEmpty()) {
            withContext(Dispatchers.Swing) { staleNodes.forEach { (_, node) -> this@UndeleteContext.networkPanel.detachNode(node) } }
            staleNodes.forEach { (model, node) -> modelNodeMap.removeIfValue(model) { it === node } }
        }
        val modelsToReAdd = LinkedHashSet(deletedModels.reversed())
        // Adds models back to parent groups. Connectors go last: their node creation waits for their
        // endpoints' nodes, and the endpoints may be among the models restored here.
        val (connectors, others) = modelsToReAdd.partition { it.waitsForEndpointNodes() }
        val collectionNeurons = others.filterIsInstance<Neuron>().filter { immediateParent(it) is NeuronCollection }
        try {
            restoreCollectionNeurons(collectionNeurons)
            (others - collectionNeurons.toSet() + connectors).forEach { reAddToGroup(it) }
            // Add all models without parents back
            network.addNetworkModelsAsync(
                modelsToReAdd.filter { hasNoParent(it) },
                usePlacementManager = false,
                useAutoAssignedId = false
            ).awaitAll()
            pendingChildAdds.awaitAll()
            pendingChildAttaches.forEach { (overlayNode, model) ->
                modelNodeMap.peek(model)?.let { overlayNode.addNode(it) }
            }
        } finally {
            pendingChildAdds.clear()
            pendingChildAttaches.clear()
        }
        // Finalize recreation. afterRestore re-establishes a model's external links (a Connector
        // re-registers with its endpoint layers, a Synapse with its neurons' fan-in/out, a SynapseGroup
        // with its layers, etc.). Call it on every restored model whose parent is NOT itself being
        // restored: parentless models, and models re-added into a container that survived the deletion
        // (e.g. one weight matrix put back into an existing subnetwork). Children whose parent is also
        // restored are finalized by that parent's afterRestore (Subnetwork/SupervisedModel recurse), so
        // they are skipped here to avoid double-registration (afterRestore is not idempotent).
        modelsToReAdd
            .filter { val parent = immediateParent(it); parent == null || parent !in modelsToReAdd }
            .forEach { it.afterRestore() }
    }

}

/**
 * Delete [models] and put the deletion on the undo stack. If the caller is cancelled partway, the models deleted by
 * then are what is recorded, so a deletion that stops early can still be undone. Nothing is undone or redone while
 * this runs.
 *
 * @param description what the deletion is called in the undo history, given how many of [models] were deleted
 * @return what was deleted, which includes what went with the models, such as the synapses of a deleted neuron
 */
suspend fun NetworkPanel.deleteWithUndo(
    models: List<NetworkModel>,
    description: (count: Int) -> String
): List<NetworkModel> = undoManager.exclusive {
    val toDelete = models.sortedBy { updatingOrder(it) }.reversed()
    var undeleteContext = UndeleteContext(this, toDelete)
    val requested = mutableListOf<NetworkModel>()
    val deletedFirst = mutableListOf<NetworkModel>()
    try {
        for (model in toDelete) {
            currentCoroutineContext().ensureActive()
            // One model's deletion is never left half done, since what it took with it is only known at the end
            withContext(NonCancellable) { deletedFirst += network.deleteModels(listOf(model)) }
            requested += model
        }
    } finally {
        if (deletedFirst.isNotEmpty()) {
            var deletedModels: List<NetworkModel> = deletedFirst
            undoManager.addUndoableAction(
                description = description(requested.size),
                undo = { undeleteContext.restore(deletedModels) },
                // Snapshotted again, so that the next undo restores the network as this deletion found it
                redo = {
                    undeleteContext = UndeleteContext(this, requested)
                    deletedModels = network.deleteModels(requested)
                }
            )
        }
    }
    deletedFirst
}

/**
 * Put on the undo stack the adding of [models], which are already in the network. Undoing deletes them along with
 * whatever has come to depend on them since, such as synapses made to an added neuron, and redoing brings all of it
 * back.
 */
fun NetworkPanel.recordAddition(models: List<NetworkModel>, description: String) {
    if (models.isEmpty()) return
    val ordered = models.sortedBy { updatingOrder(it) }
    var undeleteContext: UndeleteContext? = null
    var deletedModels = emptyList<NetworkModel>()
    undoManager.addUndoableAction(
        description = description,
        undo = {
            undeleteContext = UndeleteContext(this, ordered)
            deletedModels = network.deleteModels(ordered.reversed())
        },
        redo = { undeleteContext?.restore(deletedModels) }
    )
}

/**
 * Add [models] to the network and put the addition on the undo stack, with nothing undone or redone in between.
 *
 * @param description what the addition is called in the undo history
 * @return the models that went in. One the network turns down, such as a synapse between neurons that are already
 * connected, is left out: it is not in the network, and deleting it to undo would unhook the synapse that is. The
 * neurons that a new neuron collection brings with it are included, before the collection.
 */
suspend fun NetworkPanel.addWithUndo(models: List<NetworkModel>, description: String): List<NetworkModel> =
    makeAndAddWithUndo(description) { models }

/**
 * Make models and add them as [addWithUndo] does, with the making inside the same hold on the undo history. Nothing
 * is deleted, undone or redone between [make] looking at the network and its models going in, and nothing is made if
 * the wait for the hold is cancelled. This is for models that hook themselves to one in the network as they are made.
 *
 * @param make returns the models to add. What it throws is passed on, with nothing added.
 */
suspend fun NetworkPanel.makeAndAddWithUndo(
    description: String,
    make: suspend () -> List<NetworkModel>
): List<NetworkModel> {
    val added = mutableListOf<NetworkModel>()
    // Added and recorded before waiting for the canvas, so that a cancel while waiting leaves nothing unrecorded
    val pending = undoManager.exclusive {
        make().flatMap { network.addModelWithParts(it) }.map { (model, pending) -> pending.also { added += model } }
            .also { recordAddition(added, description) }
    }
    pending.awaitAll()
    return added
}
