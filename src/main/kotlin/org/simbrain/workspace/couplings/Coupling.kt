package org.simbrain.workspace.couplings

import org.simbrain.workspace.*
import java.lang.reflect.Method
import java.lang.reflect.Type

/**
 * A pair containing a producer and a consumer, with an optional chain of [transforms] between them.
 * When updated, the producer produces a value, the transforms are applied in order, and the consumer
 * consumes the result.
 *
 * @see http://www.simbrain.net/Documentation/docs/Pages/Workspace/Couplings.html
 * @see https://www.youtube.com/watch?v=zDUY9mUKZ-I
 */
class Coupling private constructor(
    val producer: Producer,
    val consumer: Consumer,
    val transforms: List<CouplingOperation<*, *>>
) {

    /**
     * This is the main action!  Set the value of the consumer based on the value of the producer, run
     * through the transform chain. Suspends when an attribute method or transform does. A null from any
     * transform means "nothing this tick": the consumer is not invoked. A null from the producer is
     * delivered when the coupling has no transforms and the consumer's parameter tolerates null — the
     * behavior nullable couplings always had, e.g. clearing a label — and otherwise also skips the tick.
     *
     * Note that values are passed by reference, so that it is up to the producing or
     * consuming methods to make defensive copies as needed.
     * (cf http://www.javapractices.com/topic/TopicAction.do?Id=15)).
     */
    suspend fun update() {
        read()?.let { deliver(it) }
    }

    /**
     * The first half of [update]: read the producer and run the value through the transforms, leaving the consumer
     * alone. Null means there is nothing to deliver this tick. Reading several couplings before delivering any of
     * them lets each see the state the others have not yet changed.
     */
    suspend fun read(): Delivery? {
        var value = producer.getValue()
            ?: return if (transforms.isEmpty() && consumer.acceptsNull) Delivery(null) else null
        for (transform in transforms) {
            value = transform.applyErased(value) ?: return null
        }
        return Delivery(value)
    }

    /**
     * The second half of [update]: hand the consumer what [read] returned.
     */
    suspend fun deliver(delivery: Delivery) {
        consumer.setValue(delivery.value)
    }

    /**
     * What a coupling is to hand its consumer, which can be null where the consumer takes null.
     */
    class Delivery(val value: Any?)

    /**
     * The type of value entering the coupling; what leaves it is [consumer]'s type, which a transform
     * chain may make different.
     */
    val type: Type
        get() = producer.type

    /**
     * Identifies the coupling by its endpoints, plus the transform chain when there is one, since
     * same-endpoint couplings with different chains can coexist and lookups by id must tell them
     * apart. Coupling archives identify endpoints by attribute, not by this id.
     */
    val id: String
        get() = "${producer.id} > ${consumer.id}" +
                if (transforms.isEmpty()) "" else " [${transforms.joinToString(", ") { it.displayLabel }}]"

    val description: String
        get() = if (transforms.isEmpty()) {
            "$producer → $consumer"
        } else {
            "$producer → ${transforms.joinToString(" → ") { it.displayLabel }} → $consumer"
        }

    override fun toString() = description

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as Coupling

        if (producer != other.producer) return false
        if (consumer != other.consumer) return false
        if (transforms != other.transforms) return false

        return true
    }

    override fun hashCode(): Int {
        var result = producer.hashCode()
        result = 31 * result + consumer.hashCode()
        result = 31 * result + transforms.hashCode()
        return result
    }

    companion object {

        /**
         * Main creation method for couplings. The chain must type-check end to end: the producer's type
         * into the first transform, each transform's output into the next, and the last one (or the
         * producer, with no transforms) into the consumer, where boxed and primitive forms are
         * interchangeable (see [attributeTypesMatch]).
         */
        @Throws(MismatchedAttributesException::class)
        fun create(
            producer: Producer?,
            consumer: Consumer?,
            transforms: List<CouplingOperation<*, *>> = emptyList()
        ): Coupling {
            if (producer == null || consumer == null) {
                throw IllegalArgumentException("Producer and Consumer cannot be null")
            }
            chainError(producer, consumer, transforms)?.let { throw MismatchedAttributesException(it) }
            return Coupling(producer, consumer, transforms)
        }

        /**
         * Why this chain does not type-check between these endpoints, or null when it does. Used both
         * by [create] and for live validation in the transform editor.
         */
        fun chainError(
            producer: Producer,
            consumer: Consumer,
            transforms: List<CouplingOperation<*, *>>
        ): String? {
            var current: Type = producer.type
            var upstream = producer.toString()
            for (transform in transforms) {
                if (!attributeTypesMatch(current, transform.inputType)) {
                    return "$upstream yields ${current.attributeTypeName}, but transform " +
                            "${transform.name} takes ${transform.inputType.attributeTypeName}"
                }
                current = transform.outputType
                upstream = "transform ${transform.name}"
            }
            if (!attributeTypesMatch(current, consumer.type)) {
                return "$upstream yields ${current.attributeTypeName}, but the consumer takes " +
                        consumer.type.attributeTypeName
            }
            return null
        }
    }
}

/**
 * Return whether the specified method is producible: annotated, and taking no arguments beyond the
 * trailing continuation of a suspend function. Versions of the function that take arguments are ignored.
 */
fun Method.isProducible() = isAnnotationPresent(Producible::class.java) &&
        parameterCount == (if (isSuspendAttribute) 1 else 0)

/**
 * Return whether the specified method is consumable: annotated, and taking exactly the value argument
 * plus, for a suspend function, its trailing continuation.
 */
fun Method.isConsumable() = isAnnotationPresent(Consumable::class.java) &&
        parameterCount == (if (isSuspendAttribute) 2 else 1)
