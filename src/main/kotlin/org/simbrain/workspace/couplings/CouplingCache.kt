package org.simbrain.workspace.couplings

import org.simbrain.workspace.*
import java.lang.reflect.Method

/**
 * Cache method objects for each [AttributeContainer]. Reflection is still used to create Method objects but they are
 * cached here for quick access.
 *
 * A utility class for [CouplingManager]. Provides optimized ways to access specific sets of producers and consumers.
 * These methods should not be called directly and this class should not be instantiated outside of CouplingManager.
 *
 * @author Yulin Li
 */
class CouplingCache(val couplingManager: CouplingManager) {

    /**
     * Get all the [Producible] or [Consumable] methods of an [AttributeContainer].
     */
    fun getMethods(container: AttributeContainer): List<Method> {
        return getMethods(container.javaClass)
    }

    fun getMethods(containerClass: Class<AttributeContainer>): List<Method> = AttributeLookup.methods(containerClass)

    fun getProducibleMethods(container: AttributeContainer): List<Method> {
        return getMethods(container).filter { it.isProducible() }
    }

    fun getProducibleMethods(containerClass: Class<AttributeContainer>): List<Method> {
        return getMethods(containerClass).filter { it.isProducible() }
    }

    fun getConsumableMethods(container: AttributeContainer): List<Method> {
        return getMethods(container).filter { it.isConsumable() }
    }

    fun getConsumableMethods(containerClass: Class<AttributeContainer>): List<Method> {
        return getMethods(containerClass).filter { it.isConsumable() }
    }

    fun getVisibility(method: Method) = couplingManager.methodVisibilities.getOrElse(method) {
        AttributeLookup.defaultVisibility(method)
    }

    fun AttributeContainer.getProducer(methodName: String): Producer {
        return javaClass.findProducibleMethod(methodName)?.let { method ->
            getProducer(method)
        } ?: throw NoSuchMethodException(
                "No producible method with name $methodName was found in class ${this@CouplingCache.javaClass.simpleName}."
        )
    }

    fun AttributeContainer.getProducer(method: Method): Producer = AttributeLookup.producer(this, method)

    fun AttributeContainer.getConsumer(methodName: String): Consumer {
        return javaClass.findConsumableMethod(methodName)?.let { method ->
            this.getConsumer(method)
        } ?: throw NoSuchMethodException(
                "No consumable method with name $methodName was found in class ${this@CouplingCache.javaClass.simpleName}."
        )
    }

    fun AttributeContainer.getConsumer(method: Method): Consumer = AttributeLookup.consumer(this, method)

    fun getProducers(attributeContainer: AttributeContainer): Sequence<Producer> = sequence {
        getProducibleMethods(attributeContainer).forEach {
            yield(attributeContainer.getProducer(it))
        }
    }

    fun getConsumers(attributeContainer: AttributeContainer): Sequence<Consumer> = sequence {
        getConsumableMethods(attributeContainer).forEach {
            yield(attributeContainer.getConsumer(it))
        }
    }

    fun getProducers(workspaceComponent: WorkspaceComponent): Sequence<Producer> = sequence {
        workspaceComponent.attributeContainers.forEach { container ->
            getProducers(container).forEach {
                yield(it)
            }
        }
    }

    fun getConsumers(workspaceComponent: WorkspaceComponent): Sequence<Consumer> = sequence {
        workspaceComponent.attributeContainers.forEach { container ->
            getConsumers(container).forEach {
                yield(it)
            }
        }
    }

    fun getVisibleProducers(attributeContainer: AttributeContainer): Sequence<Producer> = sequence {
        getProducibleMethods(attributeContainer)
                .filter { getVisibility(it) }
                .forEach { yield(attributeContainer.getProducer(it)) }
    }

    fun getVisibleConsumers(attributeContainer: AttributeContainer): Sequence<Consumer> = sequence {
        getConsumableMethods(attributeContainer)
                .filter { getVisibility(it) }
                .forEach { yield(attributeContainer.getConsumer(it)) }
    }

    fun getVisibleProducers(workspaceComponent: WorkspaceComponent): Sequence<Producer> = sequence {
        workspaceComponent.attributeContainers.groupBy { it.javaClass }.entries.forEach { (clazz, containers) ->
            val methods = getProducibleMethods(clazz).filter { getVisibility(it) }
            containers.forEach { container ->
                methods.forEach { method ->
                    yield(container.getProducer(method))
                }
            }
        }
    }

    fun getVisibleProducerTree(workspaceComponent: WorkspaceComponent): Sequence<Consumer> = sequence {
        workspaceComponent.attributeContainers.map { container ->
            val producers = getVisibleProducers(container)
            container.childrenContainers
        }
    }

    fun getVisibleConsumers(workspaceComponent: WorkspaceComponent): Sequence<Consumer> = sequence {
        workspaceComponent.attributeContainers.groupBy { it.javaClass }.entries.forEach { (clazz, containers) ->
            val methods = getConsumableMethods(clazz).filter { getVisibility(it) }
            containers.forEach { container ->
                methods.forEach { method ->
                    if (method.isConsumable()) {
                        yield(container.getConsumer(method))
                    }
                }
            }
        }
    }

    fun getCompatibleVisibleProducers(
            consumer: Consumer,
            workspaceComponent: WorkspaceComponent
    ): Sequence<Producer> = sequence {
        workspaceComponent.attributeContainers.groupBy { it.javaClass }.entries.forEach { (clazz, containers) ->
            val methods = getProducibleMethods(clazz)
                    .filter { getVisibility(it) }
                    .filter { attributeTypesMatch(it.producibleType, consumer.type) }
            containers.forEach { container ->
                methods.forEach { method ->
                    yield(container.getProducer(method))
                }
            }
        }
    }

    fun getCompatibleVisibleConsumers(
            producer: Producer,
            workspaceComponent: WorkspaceComponent
    ): Sequence<Consumer> = sequence {
        workspaceComponent.attributeContainers.groupBy { it.javaClass }.entries.forEach { (clazz, containers) ->
            val methods = getConsumableMethods(clazz)
                    .filter { getVisibility(it) }
                    .filter { attributeTypesMatch(producer.type, it.consumableType) }
            containers.forEach { container ->
                methods.forEach { method ->
                    yield(container.getConsumer(method))
                }
            }
        }
    }

    private fun Class<AttributeContainer>.findConsumableMethod(name: String): Method? = methods
        .firstOrNull { it.isConsumable() && it.name == name }

    private fun Class<AttributeContainer>.findProducibleMethod(name: String): Method? = methods
        .firstOrNull { it.isProducible() && it.name == name }

}