/**
 * Finds the producible and consumable methods of [AttributeContainer]s and builds [Producer]s and [Consumer]s from
 * them. What it caches depends only on the classes involved, so one copy serves every workspace, and a network can
 * use it with no workspace at all. Which attributes a user has chosen to show is workspace state, and stays with the
 * [CouplingManager].
 */
package org.simbrain.workspace.couplings

import org.pmw.tinylog.Logger
import org.simbrain.workspace.*
import smile.math.matrix.Matrix
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

object AttributeLookup {

    private val attributeMethods = ConcurrentHashMap<Class<*>, List<Method>>()

    private val producerBuilders = ConcurrentHashMap<Method, (AttributeContainer) -> Producer>()

    private val consumerBuilders = ConcurrentHashMap<Method, (AttributeContainer) -> Consumer>()

    /**
     * The producible and consumable methods of a class, by name. Methods that share a name are ordered by the type
     * they carry, so that the order is the same from run to run.
     */
    fun methods(containerClass: Class<*>): List<Method> = attributeMethods.getOrPut(containerClass) {
        containerClass.methods
            .filter { it.isProducible() || it.isConsumable() }
            .sortedWith(compareBy({ it.name }, { it.attributeType.typeName }))
    }

    private val Method.attributeType get() = if (isProducible()) producibleType else consumableType

    /** Whether the attribute is shown in coupling menus and lists unless the user says otherwise. */
    fun defaultVisibility(method: Method): Boolean = method.getAnnotation(Producible::class.java)?.defaultVisibility
        ?: method.getAnnotation(Consumable::class.java).defaultVisibility

    fun producer(container: AttributeContainer, method: Method): Producer = producerBuilders.getOrPut(method) {
        val annotation = method.getAnnotation(Producible::class.java)
            ?: throw IllegalArgumentException("Method ${method.name} is not producible.")
        method.validateAttributeMethod()
        val containerClass = container.javaClass
        val customDescription = containerClass.findMethod(annotation.customDescriptionMethod)
        val arrayComponentsMethod = containerClass.findMethod(annotation.arrayComponentsMethod)
        if (annotation.arrayComponentsMethod.isNotEmpty() && arrayComponentsMethod == null) {
            Logger.warn(
                "${containerClass.simpleName}.${method.name} names an arrayComponentsMethod " +
                    "\"${annotation.arrayComponentsMethod}\" that does not exist, so its components are unnamed."
            )
        }
        val customPriorityMethod = containerClass.findMethod(annotation.customPriorityMethod)
        val build: (AttributeContainer) -> Producer = { attributeContainer ->
            Producer(
                attributeContainer,
                method,
                description = annotation.description,
                priority = customPriorityMethod?.invoke(attributeContainer) as? Int ?: annotation.priority,
                customDescriptionMethod = customDescription,
                arrayComponentsMethod = arrayComponentsMethod
            )
        }
        build
    }(container)

    fun consumer(container: AttributeContainer, method: Method): Consumer = consumerBuilders.getOrPut(method) {
        val annotation = method.getAnnotation(Consumable::class.java)
            ?: throw IllegalArgumentException("Method ${method.name} is not consumable.")
        method.validateAttributeMethod()
        val containerClass = container.javaClass
        val customDescription = containerClass.findMethod(annotation.customDescriptionMethod)
        val customPriorityMethod = containerClass.findMethod(annotation.customPriorityMethod)
        val build: (AttributeContainer) -> Consumer = { attributeContainer ->
            Consumer(
                attributeContainer,
                method,
                description = annotation.description,
                priority = customPriorityMethod?.invoke(attributeContainer) as? Int ?: annotation.priority,
                customDescriptionMethod = customDescription
            )
        }
        build
    }(container)

    /** Every producer of [container], in the order of [methods]. */
    fun producers(container: AttributeContainer): List<Producer> =
        methods(container.javaClass).filter { it.isProducible() }.map { producer(container, it) }

    /** Every consumer of [container], in the order of [methods]. */
    fun consumers(container: AttributeContainer): List<Consumer> =
        methods(container.javaClass).filter { it.isConsumable() }.map { consumer(container, it) }

    /**
     * The size of the arrays [container] works with, or null when that can't be told: sampled from its own array
     * and matrix producers, which by convention match what its consumers accept. Only producers that can be read
     * without suspending are sampled, and only an answer they agree on counts.
     */
    fun arraySize(container: AttributeContainer): Int? = runCatching {
        producers(container)
            .mapNotNull { candidate ->
                // A hint only; a getter that objects to being sampled simply contributes nothing
                when (val value = runCatching { candidate.tryGetValueNow() }.getOrNull()) {
                    is DoubleArray -> value.size
                    is Matrix -> value.size().toInt()
                    else -> null
                }
            }
            .distinct()
            .singleOrNull()
            ?.takeIf { it > 0 }
    }.getOrNull()

    private fun Class<*>.findMethod(name: String): Method? = methods.find { it.name == name }
}
