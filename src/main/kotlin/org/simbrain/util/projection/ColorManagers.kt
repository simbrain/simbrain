/**
 * Strategies for coloring projection plot points. Each manager blends between the owning [Projector]'s
 * theme-aware [Projector.baseColor] (resolved for the active light/dark mode at query time) and an accent color.
 */
package org.simbrain.util.projection

import org.simbrain.plot.PlotPreferences
import org.simbrain.util.HSBInterpolate
import org.simbrain.util.UserParameter
import org.simbrain.util.math.SimbrainMath.max
import org.simbrain.util.propertyeditor.CopyableObject
import org.simbrain.util.propertyeditor.CustomTypeName
import org.simbrain.util.toHSB
import java.awt.Color
import kotlin.math.min

/**
 * Manages the colors of datapoints in a [DataPoint]]. Most subclasses maintain a mapping from datapoints to values
 * which are then mapped to colors.
 */
abstract class ColoringManager: CopyableObject {

    /**
     * Gets the color associated with a datapoint. This is called once per datapoint every iteration so avoid
     * computationally intensive code.
     */
    context(projector: Projector)
    abstract fun getColor(dataPoint: DataPoint): Color?

    context(projector: Projector)
    abstract fun getActivation(dataPoint: DataPoint): Double

    /**
     * Sets this point as the "active" point, i.e the [Dataset.currentPoint].
     */
    abstract fun activate(dataPoint: DataPoint)

    /**
     * Update colors associated with all points in the [Dataset]
     */
    abstract fun updateAllColors()

    abstract fun reset()

    override fun getTypeList() = coloringManagerTypes

}

val coloringManagerTypes = listOf(
    NoOpColoringManager::class.java,
    DecayColoringManager::class.java,
    FrequencyColoringManager::class.java,
    MarkovColoringManager::class.java,
    HaloColoringManager::class.java,
)

/**
 * "Null" coloring manager for when we don't use colors.
 */
@CustomTypeName("None")
class NoOpColoringManager: ColoringManager() {


    context(projector: Projector)
    override fun getColor(dataPoint: DataPoint): Color? {
        return null
    }

    context(projector: Projector)
    override fun getActivation(dataPoint: DataPoint): Double = 0.0

    override fun activate(dataPoint: DataPoint) {
    }

    override fun updateAllColors() {
    }

    override fun reset() {
    }

    override fun copy(): NoOpColoringManager {
        return NoOpColoringManager()
    }

}


/**
 * When activated a color goes to [Projector.hotColor] then decays to [Projector.baseColor] in a set number of steps.
 */
@CustomTypeName("Decay")
class DecayColoringManager: ColoringManager() {

    @UserParameter(label = "Steps", description = "Steps to base color", minimumValue = 0.0)
    var stepsToBase = 100
        set(value) {
            if (field != value) {
                field = value
                updateAllColors()
            }
        }

    /**
     * A list of colors indexed by values.
     */
    lateinit var valuesToColors: List<Color>

    /** The (base, hot, steps) inputs [valuesToColors] was built from; the gradient is rebuilt when any changes. */
    private var valuesToColorsKey: Triple<Color, Color, Int>? = null

    context(projector: Projector)
    fun initColors(): List<Color> {
        return HSBInterpolate(projector.baseColor.resolved.toHSB(), projector.hotColor.toHSB(), stepsToBase)
    }

    private val pointsToValues: MutableMap<DataPoint, Int> = HashMap()

    override fun activate(dataPoint: DataPoint) {
        pointsToValues[dataPoint] = stepsToBase - 1
    }

    context(projector: Projector)
    override fun getColor(dataPoint: DataPoint): Color {
        val key = Triple(projector.baseColor.resolved, projector.hotColor, stepsToBase)
        if (key != valuesToColorsKey) {
            valuesToColors = initColors()
            valuesToColorsKey = key
        }
        val colorIndex = pointsToValues.getOrDefault(dataPoint, 0)
        return valuesToColors[colorIndex]
    }

    context(projector: Projector)
    override fun getActivation(dataPoint: DataPoint) = TODO("not implemented")

    override fun updateAllColors() {
       pointsToValues.keys.forEach { dataPoint ->
           pointsToValues[dataPoint]?.let {
               if (it > 0) {
                   pointsToValues[dataPoint] = min(it - 1, stepsToBase - 1)
               }
           }
       }
    }

    override fun reset() {
        pointsToValues.clear()
    }

    override fun copy(): DecayColoringManager {
        return DecayColoringManager().also {
            it.stepsToBase = stepsToBase
        }
    }

}

/**
 * Colors points so that more frequently visited points are colored hotter.
 */
@CustomTypeName("Frequency")
class FrequencyColoringManager: ColoringManager() {

    @UserParameter(label = "High frequency color", order = 10)
    var highFrequencyColor: Color = PlotPreferences.projectionHighlightColor

    private val visitCounts: MutableMap<DataPoint, Int> = HashMap()

    private var maxCount = 1

    override fun activate(dataPoint: DataPoint) {
        val count = visitCounts.getOrDefault(dataPoint, 0)
        visitCounts[dataPoint] = count + 1
        maxCount = max(maxCount, count + 1)
    }

    context(projector: Projector)
    override fun getColor(dataPoint: DataPoint): Color {
        val t = getActivation(dataPoint)
        return HSBInterpolate(projector.baseColor.resolved.toHSB(), highFrequencyColor.toHSB(), t)
    }

    context(projector: Projector)
    override fun getActivation(dataPoint: DataPoint) = (visitCounts[dataPoint] ?: 0).toDouble() / maxCount

    override fun updateAllColors() {
    }

    override fun reset() {
        maxCount = 1
        visitCounts.clear()
    }

    override fun copy() = FrequencyColoringManager().also {
        it.highFrequencyColor = highFrequencyColor
    }

}

@CustomTypeName("Markov")
class MarkovColoringManager: ColoringManager() {

    @UserParameter(label = "High probability color", order = 10)
    var highProbabilityColor: Color = PlotPreferences.projectionHighlightColor

    private val transitionCounts: MutableMap<DataPoint, MutableMap<DataPoint, Int>> = HashMap()

    private var lastPoint: DataPoint? = null

    private var maxCounts: MutableMap<DataPoint, Int> = HashMap()

    override fun activate(dataPoint: DataPoint) {
        lastPoint?.let { prev ->
            transitionCounts.getOrPut(prev) {
                mutableMapOf()
            }
            val count = transitionCounts[prev]!![dataPoint] ?: 0
            transitionCounts[prev]!![dataPoint] = count + 1
            maxCounts[prev] = max(maxCounts[prev]?:0, count + 1)
        }
        lastPoint = dataPoint
    }

    context(projector: Projector)
    override fun getColor(dataPoint: DataPoint): Color {
        val t = getActivation(dataPoint)
        return HSBInterpolate(projector.baseColor.resolved.toHSB(), highProbabilityColor.toHSB(), t)
    }

    context(projector: Projector)
    override fun getActivation(dataPoint: DataPoint): Double {
        val currentPoint = projector.dataset.currentPoint
        return (transitionCounts[currentPoint]?.get(dataPoint) ?: 0).toDouble() / (maxCounts[currentPoint] ?: 1).coerceAtLeast(1)
    }

    override fun updateAllColors() {
    }

    override fun reset() {
        maxCounts.clear()
        transitionCounts.clear()
        lastPoint = null
    }

    override fun copy() = MarkovColoringManager().also {
        it.highProbabilityColor = highProbabilityColor
    }

}

@CustomTypeName("Halo")
class HaloColoringManager: ColoringManager() {

    @UserParameter(label = "Radius", description = "Radius of the halo", minimumValue = 0.0)
    var radius = 0.2
        set(value) {
            field = value
            updateAllColors()
        }

    var useCustomCenter = false

    private var center: DataPoint? = null

    var customCenter
        get() = center
        set(value) {
            useCustomCenter = true
            center = value
        }

    override fun activate(dataPoint: DataPoint) {
        if (!useCustomCenter) {
            center = dataPoint
        }
    }

    context(projector: Projector)
    override fun getColor(dataPoint: DataPoint): Color {
        val t = getActivation(dataPoint)
        return HSBInterpolate(projector.hotColor.toHSB(), projector.baseColor.resolved.toHSB(), t)
    }

    context(projector: Projector)
    override fun getActivation(dataPoint: DataPoint) = center?.let { target ->
        val distance = dataPoint.euclideanDistance(target)
        (distance / radius).coerceIn(0.0, 1.0)
    } ?: 0.0

    override fun updateAllColors() {
    }

    override fun reset() {

    }

    override fun copy(): HaloColoringManager {
        return HaloColoringManager().also {
            it.radius = radius
        }
    }

}

@CustomTypeName("AuxData")
class AuxDataColoringManager: ColoringManager() {

    context(projector: Projector)
    override fun getColor(dataPoint: DataPoint): Color? {
        return dataPoint.aux as? Color
    }

    context(projector: Projector)
    override fun getActivation(dataPoint: DataPoint) = 0.0

    override fun activate(dataPoint: DataPoint) {

    }

    override fun updateAllColors() {
    }

    override fun reset() {
    }

    override fun copy(): CopyableObject = AuxDataColoringManager()

}
