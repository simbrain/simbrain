/** Tests the links that documentation can use, and checks those in the documentation of the simulations. */
package org.simbrain.docviewer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.simbrain.custom_sims.simulations
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.JViewport
import javax.swing.SwingUtilities
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument

class DocLinksTest {

    private fun render(markdown: String) = DocViewer().apply { text = markdown; render() }.renderedText

    private fun headingIds(html: String) = Regex("<h[1-6] id=\"([^\"]*)\">").findAll(html).map { it.groupValues[1] }.toList()

    /** The problems with the heading and simulation links in some markdown. */
    private fun brokenLinks(markdown: String): List<String> {
        val html = render(markdown)
        val anchors = Regex("(?:id|name)=\"([^\"]*)\"").findAll(html).map { it.groupValues[1] }.toSet()
        return Regex("href=\"([^\"]*)\"").findAll(html).map { it.groupValues[1].replace("&amp;", "&") }.filter { href ->
            when (val link = DocLink.parse(href)) {
                is DocLink.Anchor -> link.id !in anchors
                is DocLink.Simulation -> findSimulationByName(link.name) == null
                // What rendering makes of a target in angle brackets that has no spaces
                is DocLink.External -> link.href.isEmpty()
            }
        }.toList()
    }

    private fun showDocument(markdown: String, openSimulation: (String) -> Unit = {}) =
        DocViewerViewPanel(openSimulation).apply {
            text = render(markdown)
            setSize(400, 300)
            // Laying out html settles its height only after its width is known
            repeat(3) { layoutAll() }
        }

    private fun java.awt.Container.layoutAll() {
        doLayout()
        components.filterIsInstance<java.awt.Container>().forEach { it.layoutAll() }
    }

    private fun DocViewerViewPanel.clickLink(href: String) {
        val links = (renderedTextPanel.document as HTMLDocument).getIterator(HTML.Tag.A)
        while (links.attributes.getAttribute(HTML.Attribute.HREF) != href) links.next()
        val place = renderedTextPanel.modelToView2D(links.startOffset + 1).bounds
        fun event(id: Int) =
            MouseEvent(renderedTextPanel, id, 0, 0, place.x + 1, place.y + place.height / 2, 1, false, MouseEvent.BUTTON1)
        renderedTextPanel.mouseMotionListeners.forEach { it.mouseMoved(event(MouseEvent.MOUSE_MOVED)) }
        renderedTextPanel.mouseListeners.forEach { it.mouseClicked(event(MouseEvent.MOUSE_CLICKED)) }
    }

    @Test
    fun `test that headings get anchors made from their text`() {
        val html = render("# Simulation Details\n\n## Activity 1: Train & `test` it\n\n### E/I *balance*")
        assertEquals(listOf("simulation-details", "activity-1-train--test-it", "ei-balance"), headingIds(html))
    }

    @Test
    fun `test that repeated headings get different anchors`() {
        assertEquals(listOf("notes", "notes-1", "notes-2"), headingIds(render("# Notes\n\n# Notes\n\n# Notes")))
    }

    @Test
    fun `test that headings shown as code are left alone`() {
        assertEquals(emptyList<String>(), headingIds(render("```\n<h1>Title</h1>\n# Title\n```")))
    }

    @Test
    fun `test that every simulation can be linked to by its menu name`() {
        val names = simulations.items.map { it.first }.toList()
        assertEquals(names.distinct(), names)
        assertEquals(emptyList<String>(), names.flatMap { name ->
            brokenLinks(if (" " in name) "[link](<sim:$name>)" else "[link](sim:$name)")
        })
    }

    @Test
    fun `test that links to missing headings and simulations are found`() {
        val markdown = "# Intro\n\n[a](#intro) [b](#outro) [c](sim:XOR) [d](<sim:No such sim>) [e](https://simbrain.net)"
        assertEquals(listOf("#outro", "sim:No%20such%20sim"), brokenLinks(markdown))
        assertEquals(listOf(""), brokenLinks("[XOR](<sim:XOR>)"))
        assertNotNull(findSimulationByName("XOR"))
        assertNull(findSimulationByName("No such sim"))
    }

    @Test
    fun `test that links in simulation documentation lead somewhere`() {
        val tripleQuoted = Regex("\"\"\"(.*?)\"\"\"", RegexOption.DOT_MATCHES_ALL)
        val inCode = File("src/main/kotlin/org/simbrain/custom_sims").walk().filter { it.extension == "kt" }
            .flatMap { file -> tripleQuoted.findAll(file.readText()).map { file.name to it.groupValues[1].trimIndent() } }
        val inResources = File("src/main/resources/custom_sims").walk().filter { it.extension in setOf("md", "html") }
            .map { it.name to it.readText() }
        val documents = (inCode + inResources).toList() + ("DocViewer.kt" to DocViewer().text)
        assertTrue(documents.size > 50)
        val broken = documents.filter { (_, text) -> "#" in text || "sim:" in text }
            .flatMap { (name, text) -> brokenLinks(text).map { "$name: $it" } }
        assertEquals(emptyList<String>(), broken)
    }

    @Test
    fun `test that clicking a heading link scrolls the heading to the top`() {
        val filler = (1..60).joinToString("\n\n") { "Paragraph $it" }
        SwingUtilities.invokeAndWait {
            val panel = showDocument("[Go](#activities)\n\n$filler\n\n# Activities\n\n$filler")
            val pane = panel.renderedTextPanel
            val viewport = pane.parent as JViewport
            assertEquals(0, viewport.viewPosition.y)
            panel.clickLink("#activities")
            val heading = (pane.document as HTMLDocument).getElement("activities")
            assertTrue(viewport.viewPosition.y > 0)
            assertEquals(pane.modelToView2D(heading.startOffset).bounds.y, viewport.viewPosition.y)
        }
    }

    @Test
    fun `test that clicking a simulation link passes on the simulation name`() {
        val opened = mutableListOf<String>()
        SwingUtilities.invokeAndWait {
            showDocument("[CNN](<sim:CNN object recognition (100 x 100)>)") { opened.add(it) }
                .clickLink("sim:CNN%20object%20recognition%20(100%20x%20100)")
        }
        assertEquals(listOf("CNN object recognition (100 x 100)"), opened)
    }
}
