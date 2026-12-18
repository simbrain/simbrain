/**
 * A coupling between two models of one network, which is a model of that network itself: it is drawn there, saved
 * with it, and updated by it. On each network update it reads a value from its source, such as a neuron's activation
 * or a neuron array's activations, runs it through a chain of transforms, and hands the result to its target. It is
 * the way to connect a group to a single neuron, or a neuron to a group, since a transform can turn many values into
 * one or one into many.
 *
 * It carries values with the machinery of workspace couplings ([Coupling], [Producer], [Consumer] and
 * [CouplingOperation]) and has nothing else to do with a workspace: workspace couplings join components, and are
 * updated between component updates.
 *
 * The network reads every coupling before any delivers, at the start of each update, so what one coupling sends
 * does not depend on which others were made first. Nothing is learned through a coupling: training treats it as
 * outside input, and passes no error back through it.
 */
package org.simbrain.network.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.pmw.tinylog.Logger
import org.simbrain.network.events.NetworkCouplingEvents
import org.simbrain.workspace.AttributeContainer
import org.simbrain.workspace.Consumer
import org.simbrain.workspace.MismatchedAttributesException
import org.simbrain.workspace.Producer
import org.simbrain.workspace.attributeTypesMatch
import org.simbrain.workspace.couplings.ArrayToMatrixOperation
import org.simbrain.workspace.couplings.AttributeLookup
import org.simbrain.workspace.couplings.BroadcastOperation
import org.simbrain.workspace.couplings.Coupling
import org.simbrain.workspace.couplings.CouplingOperation
import org.simbrain.workspace.couplings.MatrixToArrayOperation
import org.simbrain.workspace.couplings.MeanOperation
import smile.math.matrix.Matrix
import java.lang.reflect.Type

/**
 * The primary constructor is how a saved coupling is restored: it takes the saved names as they are, so that a
 * coupling whose source or target no longer has a method of that name still loads, and says what is missing when it
 * is updated.
 */
class NetworkCoupling @XStreamConstructor private constructor(
    val source: NetworkModel,
    val target: NetworkModel,
    producerMethod: String,
    consumerMethod: String,
    consumerType: String
) : Connection() {

    override val endpoints: List<NetworkModel> get() = listOf(source, target)

    override var isEnabled: Boolean = true
        set(value) {
            val changed = field != value
            field = value
            if (changed) events.enabledChanged.fire()
        }

    @Transient
    override val events: NetworkCouplingEvents = NetworkCouplingEvents()

    /** The name of the method of [source] that the value is read from. */
    var producerMethod: String = producerMethod
        private set

    /** The name of the method of [target] that the value is handed to. */
    var consumerMethod: String = consumerMethod
        private set

    /** The type [consumerMethod] takes, which tells apart methods of [target] that share a name. */
    var consumerType: String = consumerType
        private set

    /** What the value goes through on its way, in order. Replaced as a whole by [setRoute], never edited in place. */
    var transforms: List<CouplingOperation<*, *>> = emptyList()
        private set

    /**
     * The coupling that carries the value, built from the settings above when first needed and again after they
     * change.
     */
    @Transient
    private var coupling: Coupling? = null

    /** What was read during this update and is still to be delivered. */
    @Transient
    private var pending: Coupling.Delivery? = null

    /**
     * Why the last update could not carry its value, or null if it could. A value of the wrong size is the usual
     * reason: some targets take what fits and others refuse.
     */
    @Transient
    var failure: String? = null
        private set(value) {
            val changed = field != value
            field = value
            if (changed) events.failureChanged.fire()
        }

    /** Whether either half of the update under way could not be carried out. */
    @Transient
    private var failedThisUpdate = false

    @Transient
    private var stopListening: List<() -> Unit> = emptyList()

    init {
        require(source !== target) { "A coupling joins two different objects." }
        attach()
    }

    /**
     * A coupling that sends as [route] says, between the two network models that the route's producer and consumer
     * belong to.
     *
     * @throws MismatchedAttributesException if the types do not follow from the producer through the transforms to
     * the consumer
     */
    constructor(route: Route) : this(
        route.producer.baseObject.asEnd(),
        route.consumer.baseObject.asEnd(),
        route.producer.method.name,
        route.consumer.method.name,
        route.consumer.type.typeName
    ) {
        try {
            setRoute(route)
        } catch (e: MismatchedAttributesException) {
            detach()
            throw e
        }
    }

    /**
     * A coupling from [source] to [target] that sends the way [defaultRoute] says.
     *
     * @throws IllegalArgumentException if nothing [source] sends can be received by [target]
     */
    constructor(source: NetworkModel, target: NetworkModel) : this(
        defaultRoute(source, target)
            ?: throw IllegalArgumentException(routeProblem(source, target) ?: "Nothing can be sent that way.")
    )

    constructor(source: NetworkModel, target: NetworkModel, template: NetworkCoupling) : this(source, target) {
        copyFrom(template)
    }

    /**
     * Take the settings of [template], whose ends may be other objects of the same kinds as this one's.
     */
    fun copyFrom(template: NetworkCoupling) {
        commonCopyFrom(template)
        isEnabled = template.isEnabled
        producerMethod = template.producerMethod
        consumerMethod = template.consumerMethod
        consumerType = template.consumerType
        transforms = template.transforms.map { it.copy() }
        coupling = null
        events.routeChanged.fire()
    }

    /** What the value is read from. */
    val producer: Producer
        get() = AttributeLookup.producers(source as AttributeContainer).firstOrNull { it.method.name == producerMethod }
            ?: throw IllegalStateException("${source.displayName} has nothing called $producerMethod to send.")

    /** What the value is handed to. */
    val consumer: Consumer
        get() {
            val named = AttributeLookup.consumers(target as AttributeContainer).filter { it.method.name == consumerMethod }
            return named.firstOrNull { it.type.typeName == consumerType } ?: named.firstOrNull()
                ?: throw IllegalStateException("${target.displayName} has nothing called $consumerMethod to receive with.")
        }

    /**
     * Change what is sent, where it goes, and what it goes through. The producer must be one of [source] and the
     * consumer one of [target].
     *
     * @throws MismatchedAttributesException if the types do not follow from the producer through the transforms to
     * the consumer. Nothing is changed then
     */
    fun setRoute(producer: Producer, consumer: Consumer, transforms: List<CouplingOperation<*, *>>) {
        require(producer.baseObject === source) { "$producer is not sent by ${source.displayName}." }
        require(consumer.baseObject === target) { "$consumer is not received by ${target.displayName}." }
        val replacement = Coupling.create(producer, consumer, transforms.map { it.copy() })
        producerMethod = producer.method.name
        consumerMethod = consumer.method.name
        consumerType = consumer.type.typeName
        this.transforms = replacement.transforms
        coupling = replacement
        failure = null
        events.routeChanged.fire()
    }

    fun setRoute(route: Route) = setRoute(route.producer, route.consumer, route.transforms)

    /** What is sent and where, as in "Neuron_1:Activation → Mean → Neuron_2:Add activation". */
    val description: String
        get() = runCatching { carrier().description }.getOrElse { "${source.displayName} → ${target.displayName}" }

    /**
     * Why the target may not get what it expects although the types follow, or null if nothing looks wrong. See
     * [sizeProblem].
     */
    val sizeProblem: String?
        get() = runCatching { sizeProblem(producer, consumer, transforms) }.getOrNull()

    private fun carrier(): Coupling = coupling ?: Coupling.create(producer, consumer, transforms).also { coupling = it }

    /**
     * First half of an update: read the value and run it through the transforms. The network calls this on all of its
     * couplings before it calls [deliver] on any.
     */
    suspend fun read() {
        pending = null
        failedThisUpdate = false
        if (!isEnabled) return
        guarded {
            pending = carrier().read()?.let { delivery ->
                // What was read is kept until every coupling has read, so it must not be an array that another
                // coupling's delivery can change in the meantime
                when (val value = delivery.value) {
                    is DoubleArray -> Coupling.Delivery(value.copyOf())
                    is Matrix -> Coupling.Delivery(value.clone())
                    else -> delivery
                }
            }
        }
    }

    /**
     * Second half of an update: hand over what [read] read.
     */
    suspend fun deliver() {
        val delivery = pending
        pending = null
        if (delivery != null) guarded { carrier().deliver(delivery) }
        // Only now, so that a coupling that reads but can't deliver stays failed from one update to the next
        if (!failedThisUpdate) failure = null
    }

    /**
     * Runs one half of an update. A coupling that can't carry its value says so in [failure], is logged when it
     * starts to fail, and the network update goes on.
     */
    private suspend fun guarded(step: suspend () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val cause = e.cause ?: e
            val reason = cause.message ?: cause.javaClass.simpleName
            if (failure == null) Logger.error(e, "Coupling $displayName could not carry its value: $reason")
            failedThisUpdate = true
            failure = reason
        }
    }

    /**
     * A coupling has no place of its own in what it joins, so it watches for either end being deleted and goes with
     * it. [Network.deleteModels] reports a coupling deleted this way among what it deleted, so that undo brings it
     * back.
     */
    override fun attach() {
        detach()
        stopListening = endpoints.map { end -> end.events.deleted.on { delete() } }
    }

    override fun detach() {
        stopListening.forEach { it() }
        stopListening = emptyList()
    }

    override fun toString(): String = "$displayName: $description"

    /**
     * A way to send from one object to another.
     */
    class Route(val producer: Producer, val consumer: Consumer, val transforms: List<CouplingOperation<*, *>>)

    companion object {

        /**
         * The way a new coupling from [source] to [target] sends, or null if there is none: the producer and consumer
         * that the two objects prefer, as a workspace coupling between them would use, joined directly where their
         * types match and otherwise through the one transform that makes them match. Many values go to one as their
         * mean, and one goes to many by being repeated.
         *
         * Text is left out. Every model has a label, so with text any two objects could be coupled, and a new
         * coupling between objects with nothing else in common would copy one label over the other.
         */
        fun defaultRoute(source: NetworkModel, target: NetworkModel): Route? {
            if (source !is AttributeContainer || target !is AttributeContainer) return null
            return route(
                AttributeLookup.producers(source).filter { it.type != String::class.java },
                AttributeLookup.consumers(target).filter { it.type != String::class.java }
            )
        }

        /**
         * The preferred way to send from one of [producers] to one of [consumers], chosen as [defaultRoute] chooses
         * among all of them, or null if none of the producers can be received by any of the consumers.
         */
        fun route(producers: List<Producer>, consumers: List<Consumer>): Route? =
            producers
                .flatMap { producer ->
                    consumers.mapNotNull { consumer ->
                        bridge(producer.type, consumer.type, consumer.baseObject)?.let { Route(producer, consumer, it) }
                    }
                }
                // Text is a last resort, and of two routes equally preferred the direct one wins
                .minWithOrNull(compareBy<Route>(
                    { it.producer.priority + it.consumer.priority + if (it.producer.type == String::class.java) 1 else 0 },
                    { it.transforms.size }
                ))

        private fun AttributeContainer.asEnd(): NetworkModel =
            this as? NetworkModel ?: throw IllegalArgumentException("$this is not part of a network.")

        /** Why nothing can be sent from [source] to [target], or null if something can. */
        fun routeProblem(source: NetworkModel, target: NetworkModel): String? = when {
            source === target -> "a coupling joins two different objects"
            source !is AttributeContainer -> "${source.displayName} has nothing to send"
            target !is AttributeContainer -> "${target.displayName} can't receive anything"
            defaultRoute(source, target) == null ->
                "nothing ${source.displayName} sends can be received by ${target.displayName}"
            else -> null
        }

        /**
         * Whether a route would now hand its consumer a different number of values than the consumer's object works
         * with, and if so, in words. Some objects take what fits of an array of the wrong size and others refuse it.
         * Null if the sizes agree or can't be told, as when the route carries a single value.
         */
        @Suppress("UNCHECKED_CAST")
        fun sizeProblem(producer: Producer, consumer: Consumer, transforms: List<CouplingOperation<*, *>>): String? {
            val expected = AttributeLookup.arraySize(consumer.baseObject) ?: return null
            // Copies, since a transform can keep state from one value to the next
            val sent = runBlocking {
                transforms.map { it.copy() }.fold(producer.tryGetValueNow()) { value, transform ->
                    value?.let { (transform as CouplingOperation<Any, Any>).apply(it) }
                }
            }
            val size = when (sent) {
                is DoubleArray -> sent.size
                is Matrix -> sent.size().toInt()
                else -> return null
            }
            return if (size == expected) null else
                "Sends $size value${if (size == 1) "" else "s"}, but ${consumer.containerDisplayName} takes $expected"
        }

        /**
         * The transforms that turn a value of type [from] into one of type [to]: none if they match, one if a single
         * transform does it, and null if there is no such transform.
         */
        fun bridge(from: Type, to: Type, target: AttributeContainer): List<CouplingOperation<*, *>>? {
            fun Type.isA(type: Class<*>) = attributeTypesMatch(this, type)
            return when {
                attributeTypesMatch(from, to) -> emptyList()
                from.isA(DoubleArray::class.java) && to.isA(Double::class.java) -> listOf(MeanOperation())
                from.isA(Double::class.java) && to.isA(DoubleArray::class.java) ->
                    listOf(BroadcastOperation(AttributeLookup.arraySize(target) ?: 1))
                from.isA(Matrix::class.java) && to.isA(DoubleArray::class.java) -> listOf(MatrixToArrayOperation())
                from.isA(DoubleArray::class.java) && to.isA(Matrix::class.java) -> listOf(ArrayToMatrixOperation())
                else -> null
            }
        }
    }
}

/**
 * Add to this network a coupling that sends what [producer] reads through [transforms], in order, to [consumer].
 *
 * @throws MismatchedAttributesException if the types do not follow from the producer through the transforms to the
 * consumer
 */
suspend fun Network.addCoupling(
    producer: Producer,
    consumer: Consumer,
    vararg transforms: CouplingOperation<*, *>
): NetworkCoupling = NetworkCoupling(NetworkCoupling.Route(producer, consumer, transforms.toList())).also {
    addNetworkModel(it)
}
