/**
 * The links that documentation can use besides web addresses: `#heading-anchor` for a heading in the same document, and
 * `sim:Menu name` for a simulation. [DocViewer.render] adds the heading anchors and [DocViewerViewPanel] follows the
 * links.
 */
package org.simbrain.docviewer

import org.simbrain.custom_sims.NewSimulation
import org.simbrain.custom_sims.simulations
import java.net.URLDecoder

/** Where a link in a document leads. */
sealed interface DocLink {

    /** A heading, or an html element with a name or id, in the same document. */
    data class Anchor(val id: String) : DocLink

    /** A simulation, by its name in the Simulations menu. */
    data class Simulation(val name: String) : DocLink

    /** Anything else, such as a web address. */
    data class External(val href: String) : DocLink

    companion object {
        private const val SIMULATION_PREFIX = "sim:"

        fun parse(href: String): DocLink = when {
            href.startsWith("#") -> Anchor(decode(href.removePrefix("#")))
            href.startsWith(SIMULATION_PREFIX) -> Simulation(decode(href.removePrefix(SIMULATION_PREFIX)).trim())
            else -> External(href)
        }

        /** Undoes the percent encoding that rendering applies to spaces and the like. */
        private fun decode(text: String): String = try {
            // URLDecoder reads a plus as a space, which is only right for form data
            URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            text
        }
    }
}

/** The simulation with this name in the Simulations menu, or null if there is none. */
fun findSimulationByName(name: String): NewSimulation? = simulations.items.firstOrNull { it.first == name }?.second

private val headingRegex = Regex("<h([1-6])>(.*?)</h\\1>", RegexOption.DOT_MATCHES_ALL)

private val tagOrEntityRegex = Regex("<[^>]*>|&#?\\w+;")

private val nonAnchorCharacterRegex = Regex("[^\\p{L}\\p{N}_ -]")

/**
 * Gives each heading in some html an id made from its text in the way GitHub does it: lower case, without punctuation,
 * and with hyphens for spaces. Repeated headings get `-1`, `-2` and so on.
 */
internal fun addHeadingAnchors(html: String): String {
    val used = mutableSetOf<String>()
    return headingRegex.replace(html) { match ->
        val (level, content) = match.destructured
        val base = content.replace(tagOrEntityRegex, "")
            .trim()
            .lowercase()
            .replace(nonAnchorCharacterRegex, "")
            .replace(' ', '-')
        val id = generateSequence(0) { it + 1 }
            .map { if (it == 0) base else "$base-$it" }
            .first { used.add(it) }
        "<h$level id=\"$id\">$content</h$level>"
    }
}
