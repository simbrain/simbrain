/**
 * Couplings between the models of one network: what they carry between single neurons and groups, that all of them
 * read before any delivers, and that they are saved with the network and deleted with what they join.
 */
package org.simbrain.network.core

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.network.update_actions.PriorityUpdate
import org.simbrain.workspace.MismatchedAttributesException
import org.simbrain.workspace.couplings.AttributeLookup
import org.simbrain.workspace.couplings.BroadcastOperation
import org.simbrain.workspace.couplings.MeanOperation
import org.simbrain.workspace.couplings.ScaleOperation
import org.simbrain.workspace.couplings.SumOperation

class NetworkCouplingTest {

    private fun clampedNeuron(value: Double) = Neuron().apply { activation = value; clamped = true }

    private fun Network.add(vararg models: NetworkModel) = runBlocking { addNetworkModels(*models) }

    private fun Network.collection(vararg activations: Double): NeuronCollection {
        val neurons = activations.map { clampedNeuron(it) }
        val collection = NeuronCollection(neurons)
        runBlocking {
            addNetworkModels(neurons)
            addNetworkModel(collection)
        }
        return collection
    }

    @Test
    fun `a coupling between neurons carries activation as input, as a synapse of strength one would`() {
        val net = Network()
        val source = clampedNeuron(0.5)
        val coupled = Neuron()
        val connected = Neuron()
        net.add(source, coupled, connected, NetworkCoupling(source, coupled), Synapse(source, connected, 1.0))

        net.update()

        assertEquals(0.5, coupled.activation, 1e-12)
        assertEquals(connected.activation, coupled.activation, 1e-12)
    }

    @Test
    fun `a coupling to a clamped neuron sets its activation`() {
        val net = Network()
        val source = clampedNeuron(0.5)
        val target = clampedNeuron(0.0)
        net.add(source, target, NetworkCoupling(source, target))

        net.update()

        assertEquals(0.5, target.activation, 1e-12)
    }

    @Test
    fun `a group is coupled to a single neuron through the mean of its activations`() {
        val net = Network()
        val collection = net.collection(0.2, 0.4, 0.9)
        val array = NeuronArray(4).apply { activationArray = doubleArrayOf(1.0, 0.0, 0.0, 0.0); isClamped = true }
        val fromCollection = Neuron()
        val fromArray = Neuron()
        val couplings = listOf(NetworkCoupling(collection, fromCollection), NetworkCoupling(array, fromArray))
        net.add(array, fromCollection, fromArray, *couplings.toTypedArray())

        net.update()

        assertTrue(couplings.all { it.transforms.single() is MeanOperation })
        assertEquals(0.5, fromCollection.activation, 1e-12)
        assertEquals(0.25, fromArray.activation, 1e-12)
    }

    @Test
    fun `a single neuron is coupled to a group by sending its activation to every member`() {
        val net = Network()
        val source = clampedNeuron(0.5)
        val collection = NeuronCollection(List(3) { Neuron() })
        val array = NeuronArray(4)
        net.add(source, *collection.neuronList.toTypedArray(), collection, array)
        val toCollection = NetworkCoupling(source, collection)
        val toArray = NetworkCoupling(source, array)
        net.add(toCollection, toArray)

        net.update()

        assertEquals(3, (toCollection.transforms.single() as BroadcastOperation).size)
        assertEquals(4, (toArray.transforms.single() as BroadcastOperation).size)
        assertArrayEquals(DoubleArray(3) { 0.5 }, collection.activationArray, 1e-12)
        assertArrayEquals(DoubleArray(4) { 0.5 }, array.activationArray, 1e-12)
    }

    @Test
    fun `groups of the same size are coupled directly`() {
        val net = Network()
        val source = NeuronArray(3).apply { activationArray = doubleArrayOf(0.1, 0.2, 0.3); isClamped = true }
        val target = NeuronArray(3)
        val coupling = NetworkCoupling(source, target)
        net.add(source, target, coupling)

        net.update()

        assertTrue(coupling.transforms.isEmpty())
        assertArrayEquals(doubleArrayOf(0.1, 0.2, 0.3), target.activationArray, 1e-12)
    }

    @Test
    fun `every coupling reads before any delivers, whichever was made first`() {
        for (reversed in listOf(false, true)) {
            val net = Network()
            val a = clampedNeuron(0.25)
            val b = clampedNeuron(0.75)
            val couplings = listOf(NetworkCoupling(a, b), NetworkCoupling(b, a))
            net.add(a, b, *(if (reversed) couplings.reversed() else couplings).toTypedArray())

            net.update()

            assertEquals(0.75, a.activation, 1e-12, "reversed: $reversed")
            assertEquals(0.25, b.activation, 1e-12, "reversed: $reversed")
        }
    }

    @Test
    fun `couplings are carried in a priority update too`() {
        val net = Network()
        val source = clampedNeuron(0.5)
        val target = Neuron()
        net.add(source, target, NetworkCoupling(source, target))
        net.updateManager.clear()
        net.updateManager.addAction(PriorityUpdate(net))

        net.update()

        assertEquals(0.5, target.activation, 1e-12)
    }

    @Test
    fun `a disabled coupling carries nothing`() {
        val net = Network()
        val source = clampedNeuron(0.5)
        val target = Neuron()
        net.add(source, target, NetworkCoupling(source, target).apply { isEnabled = false })

        net.update()

        assertEquals(0.0, target.activation, 1e-12)
    }

    @Test
    fun `the route can be changed, and one whose types do not follow is refused and changes nothing`() {
        val net = Network()
        val collection = net.collection(0.2, 0.4)
        val target = Neuron()
        val coupling = NetworkCoupling(collection, target)
        net.add(target, coupling)
        val before = coupling.description

        assertThrows(MismatchedAttributesException::class.java) {
            coupling.setRoute(coupling.producer, coupling.consumer, emptyList())
        }
        assertEquals(before, coupling.description)

        coupling.setRoute(coupling.producer, coupling.consumer, listOf(SumOperation(), ScaleOperation(0.5)))
        net.update()
        assertEquals(0.3, target.activation, 1e-12)
    }

    @Test
    fun `a coupling can't join an object to itself or one that sends nothing to one that receives`() {
        val neuron = Neuron()
        assertThrows(IllegalArgumentException::class.java) { NetworkCoupling(neuron, neuron) }
        val text = NetworkTextObject("text")
        assertEquals("${text.displayName} has nothing to send", NetworkCoupling.routeProblem(text, neuron))
        assertThrows(IllegalArgumentException::class.java) { NetworkCoupling(text, neuron) }
    }

    @Test
    fun `a coupling that can't carry its value says why and the update goes on`() {
        val net = Network()
        val source = clampedNeuron(0.5)
        val array = NeuronArray(4)
        val other = Neuron()
        val failing = NetworkCoupling(source, array)
        net.add(source, array, other, failing, NetworkCoupling(source, other))
        failing.setRoute(failing.producer, failing.consumer, listOf(BroadcastOperation(2)))

        net.update()

        assertNotNull(failing.failure)
        assertEquals(0.5, other.activation, 1e-12)

        failing.setRoute(failing.producer, failing.consumer, listOf(BroadcastOperation(4)))
        net.update()
        assertNull(failing.failure)
        assertArrayEquals(DoubleArray(4) { 0.5 }, array.activationArray, 1e-12)
    }

    @Test
    fun `deleting either end deletes the coupling and reports it, and it carries nothing afterwards`() = runBlocking {
        val net = Network()
        val source = clampedNeuron(0.5)
        val target = Neuron()
        val bystander = Neuron()
        val coupling = NetworkCoupling(source, target)
        val kept = NetworkCoupling(source, bystander)
        net.addNetworkModels(source, target, bystander, coupling, kept)

        val deleted = net.deleteModels(listOf(target))

        assertTrue(coupling in deleted, "the coupling must be reported for undo")
        assertFalse(kept in deleted)
        assertEquals(listOf(kept), net.getModels<NetworkCoupling>().toList())
        net.update()
        assertEquals(0.5, bystander.activation, 1e-12)
    }

    @Test
    fun `deleting a group deletes a coupling to one of its neurons`() = runBlocking {
        val net = Network()
        val collection = net.collection(0.2, 0.4)
        val outside = Neuron()
        val coupling = NetworkCoupling(collection.neuronList.first(), outside)
        net.addNetworkModels(outside, coupling)

        val deleted = net.deleteModels(collection.neuronList + collection)

        assertTrue(coupling in deleted)
        assertTrue(net.getModels<NetworkCoupling>().isEmpty())
    }

    @Test
    fun `a deleted coupling can be put back and carries again`() = runBlocking {
        val net = Network()
        val source = clampedNeuron(0.5)
        val target = Neuron()
        val coupling = NetworkCoupling(source, target)
        net.addNetworkModels(source, target, coupling)

        coupling.delete()
        net.update()
        assertEquals(0.0, target.activation, 1e-12)

        net.addNetworkModel(coupling, usePlacementManager = false, useAutoAssignedId = false)
        coupling.afterRestore()
        net.update()
        assertEquals(0.5, target.activation, 1e-12)
        assertTrue(coupling in net.deleteModels(listOf(source)), "it must go with its ends again once put back")
    }

    @Test
    fun `xml round trip preserves the route and the restored coupling carries and is deleted with its ends`() = runBlocking {
        val net = Network()
        val collection = net.collection(0.2, 0.4)
        val target = Neuron().apply { label = "target" }
        val array = NeuronArray(3)
        val coupling = NetworkCoupling(collection, target).apply { label = "kept" }
        coupling.setRoute(coupling.producer, coupling.consumer, listOf(SumOperation(), ScaleOperation(0.5)))
        val toArray = NetworkCoupling(target, array)
        val matrixConsumer = AttributeLookup.consumers(array).single { it.type.typeName != toArray.consumerType && it.method.name == toArray.consumerMethod }
        toArray.isEnabled = false
        net.addNetworkModels(target, array, coupling, toArray)

        val restored = getNetworkXStream().fromXML(getNetworkXStream().toXML(net)) as Network
        val restoredCouplings = restored.getModels<NetworkCoupling>().toList()
        val kept = restoredCouplings.single { it.label == "kept" }
        val restoredTarget = restored.getModels<Neuron>().single { it.label == "target" }

        assertEquals(2, restoredCouplings.size)
        assertSame(restoredTarget, kept.target)
        assertEquals(listOf("Sum", "Scale ×0.5"), kept.transforms.map { it.displayLabel })
        assertEquals(coupling.description, kept.description)
        assertEquals(toArray.consumerType, restoredCouplings.single { it !== kept }.consumer.type.typeName)
        assertTrue(kept.isEnabled)
        assertFalse(restoredCouplings.single { it !== kept }.isEnabled)
        assertTrue(matrixConsumer.type.typeName != toArray.consumerType)
        restored.update()
        assertEquals(0.3, restoredTarget.activation, 1e-12)

        assertTrue(kept in restored.deleteModels(listOf(restoredTarget)))
    }

    @Test
    fun `a route is checked for handing its target the wrong number of values`() {
        val net = Network()
        val source = NeuronArray(8)
        val same = NeuronArray(8)
        val smaller = NeuronArray(5)
        val neuron = Neuron()
        net.add(source, same, smaller, neuron)

        assertNull(NetworkCoupling(source, same).sizeProblem)
        assertEquals("Sends 8 values, but ${smaller.id} takes 5", NetworkCoupling(source, smaller).sizeProblem)
        assertNull(NetworkCoupling(source, neuron).sizeProblem)
        assertNull(NetworkCoupling(neuron, smaller).sizeProblem)
    }

    @Test
    fun `turning a coupling off and on is announced once each`() {
        val coupling = NetworkCoupling(Neuron(), Neuron())
        var announced = 0
        coupling.events.enabledChanged.on(kotlinx.coroutines.Dispatchers.Unconfined) { announced++ }

        coupling.isEnabled = false
        coupling.isEnabled = false
        coupling.isEnabled = true

        assertEquals(2, announced)
    }

    @Test
    fun `pairs open to coupling leave out connections, pairs already coupled and what can't be joined`() {
        val net = Network()
        val (a, b, c) = List(3) { Neuron() }
        val synapse = Synapse(b, c)
        val text = NetworkTextObject("note")
        net.add(a, b, c, synapse, text, NetworkCoupling(a, b))

        assertEquals(listOf(a to c), net.openCouplingPairs(listOf(a), listOf(a, b, c, synapse, text)))
        assertEquals(listOf(a to synapse), net.openCouplingPairs(listOf(a), listOf(synapse)))
        assertEquals(listOf(b to a), net.openCouplingPairs(listOf(b), listOf(a)))
        assertEquals("already connected by a coupling", net.couplingProblem(listOf(a), listOf(b)))
        assertEquals("select source and target objects", net.couplingProblem(listOf(a), listOf(text)))
        assertNull(net.couplingProblem(listOf(a), listOf(b, c)))
    }

    @Test
    fun `a coupling made from a route sends that way and one whose types do not follow is refused`() {
        val net = Network()
        val collection = net.collection(0.2, 0.4)
        val target = clampedNeuron(0.0)
        val producer = AttributeLookup.producers(collection).first { it.method.name == "getActivationArray" }
        val consumer = AttributeLookup.consumers(target).first { it.method.name == "setActivation" }
        net.add(target)
        runBlocking { net.addCoupling(producer, consumer, SumOperation(), ScaleOperation(0.5)) }

        net.update()

        assertEquals(0.3, target.activation, 1e-12)
        assertThrows(MismatchedAttributesException::class.java) {
            NetworkCoupling(NetworkCoupling.Route(producer, consumer, emptyList()))
        }
    }

    @Test
    fun `a saved coupling whose source no longer has what it sent still loads and says so`() {
        val net = Network()
        val source = clampedNeuron(0.5)
        val target = Neuron()
        net.add(source, target, NetworkCoupling(source, target))
        val xml = getNetworkXStream().toXML(net)
        assertTrue("<producerMethod>getActivation</producerMethod>" in xml, xml)

        val restored = getNetworkXStream()
            .fromXML(xml.replace("<producerMethod>getActivation<", "<producerMethod>getGone<")) as Network
        restored.update()

        val failure = restored.getModels<NetworkCoupling>().single().failure
        assertNotNull(failure)
        assertTrue("getGone" in failure!!, failure)
    }

    @Test
    fun `a coupling that keeps failing announces it once and stays failed until a whole update succeeds`() {
        val net = Network()
        val source = clampedNeuron(0.5)
        val target = NeuronArray(4)
        val coupling = NetworkCoupling(source, target)
        coupling.setRoute(coupling.producer, coupling.consumer, listOf(BroadcastOperation(2)))
        net.add(source, target, coupling)
        var announced = 0
        coupling.events.failureChanged.on(kotlinx.coroutines.Dispatchers.Unconfined) { announced++ }

        repeat(3) { net.update() }
        assertNotNull(coupling.failure)
        assertEquals(1, announced)

        coupling.setRoute(coupling.producer, coupling.consumer, listOf(BroadcastOperation(4)))
        net.update()
        assertNull(coupling.failure)
    }

    @Test
    fun `a label is not a way to couple objects that have nothing else in common`() {
        val net = Network()
        val neuron = Neuron()
        val subnetwork = org.simbrain.network.subnetworks.Hopfield(4)
        net.add(neuron, subnetwork)

        assertNull(NetworkCoupling.defaultRoute(neuron, subnetwork))
        assertEquals(
            "nothing ${neuron.displayName} sends can be received by ${subnetwork.displayName}",
            net.couplingProblem(listOf(neuron), listOf(subnetwork))
        )
    }

    @Test
    fun `couplings carry in an update sequence without buffered or priority update`() {
        val net = Network()
        val source = clampedNeuron(0.5)
        val target = Neuron()
        net.add(source, target, NetworkCoupling(source, target))
        net.updateManager.clear()
        net.updateManager.addAction(org.simbrain.network.update_actions.UpdateNetworkModel(target, net))

        net.update()

        assertEquals(0.5, target.activation, 1e-12)
    }

    @Test
    fun `a collection given along with its own neurons is coupled as the collection`() {
        val net = Network()
        val collection = net.collection(0.2, 0.4)
        val target = Neuron()
        net.add(target)

        assertEquals(
            listOf<Pair<NetworkModel, NetworkModel>>(collection to target),
            net.openCouplingPairs(collection.neuronList + collection, listOf(target))
        )
        assertEquals(
            listOf<Pair<NetworkModel, NetworkModel>>(target to collection),
            net.openCouplingPairs(listOf(target), collection.neuronList + collection)
        )
    }

    @Test
    fun `a synapse inside a synapse group is not offered for coupling`() {
        val net = Network()
        val left = net.collection(0.0, 0.0)
        val right = net.collection(0.0, 0.0)
        val group = SynapseGroup(left, right)
        val neuron = Neuron()
        net.add(group, neuron)
        val inside = group.synapses.first()

        assertTrue(net.openCouplingPairs(listOf(neuron), listOf(inside)).isEmpty())
        assertEquals(
            "a synapse inside a synapse group can't be coupled by itself",
            net.couplingProblem(listOf(neuron), listOf(inside))
        )
    }

    @Test
    fun `a coupling copied onto other ends keeps its route`() {
        val net = Network()
        val first = net.collection(0.2, 0.4)
        val second = net.collection(1.0, 0.5)
        val targets = List(2) { Neuron() }
        val original = NetworkCoupling(first, targets[0])
        original.setRoute(original.producer, original.consumer, listOf(SumOperation()))
        val copy = NetworkCoupling(second, targets[1], original)
        net.add(*targets.toTypedArray(), original, copy)

        net.update()

        assertEquals(0.6, targets[0].activation, 1e-12)
        assertEquals(1.5, targets[1].activation, 1e-12)
    }
}
