/**
 * The text size of rendered documentation. One zoom level is shared by the sidebar and every document viewer, and is
 * remembered between sessions. [DocViewerViewPanel] applies it and provides the menu and keys that change it.
 */
package org.simbrain.docviewer

import org.simbrain.util.IntegerPreference
import org.simbrain.util.PreferenceHolder
import kotlin.math.roundToInt

object DocViewerPreferences : PreferenceHolder() {

    /** Text size as a percentage of the standard size. */
    var textZoom by IntegerPreference(DocTextZoom.STANDARD)
}

internal object DocTextZoom {

    const val STANDARD = 100

    val levels = listOf(75, 90, 100, 110, 125, 150, 175, 200, 250)

    /** Point sizes at the standard zoom. */
    private val fontSizes = mapOf("body" to 12, "h1" to 18, "h2" to 13, "h3" to 12, "h4" to 12, "code" to 11)

    fun larger(zoom: Int): Int = levels.firstOrNull { it > zoom } ?: levels.last()

    fun smaller(zoom: Int): Int = levels.lastOrNull { it < zoom } ?: levels.first()

    /** The style rules that set the font sizes at this zoom. */
    fun cssRules(zoom: Int): List<String> = fontSizes.map { (selector, size) ->
        "$selector { font-size: ${(size * zoom / 100.0).roundToInt()}pt; }"
    }

    /** Change the zoom everywhere. */
    fun set(zoom: Int) {
        if (zoom == DocViewerPreferences.textZoom) return
        DocViewerPreferences.textZoom = zoom
        DocViewerPreferences.fireChanged()
    }
}
