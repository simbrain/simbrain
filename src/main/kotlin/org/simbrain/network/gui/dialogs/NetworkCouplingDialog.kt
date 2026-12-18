/**
 * Edits a [NetworkCoupling]: its label and whether it is on, what its source sends, what its target receives with,
 * and the transforms in between, which open in the same editor that workspace couplings use. The choices are checked
 * as they are made. A route whose types do not follow can't be applied, and one that would hand the target a
 * different number of values than it has is allowed with a warning. Changing the route can be undone.
 */
package org.simbrain.network.gui.dialogs

import org.simbrain.network.core.NetworkCoupling
import org.simbrain.network.gui.NetworkPanel
import org.simbrain.util.LabelledItemPanel
import org.simbrain.util.StandardDialog
import org.simbrain.util.Theme
import org.simbrain.util.applyDialogPadding
import org.simbrain.util.propertyeditor.AnnotatedPropertyEditor
import org.simbrain.workspace.Attribute
import org.simbrain.workspace.AttributeContainer
import org.simbrain.workspace.Consumer
import org.simbrain.workspace.Producer
import org.simbrain.workspace.attributeTypeName
import org.simbrain.workspace.couplings.AttributeLookup
import org.simbrain.workspace.couplings.Coupling
import org.simbrain.workspace.couplings.CouplingOperation
import org.simbrain.workspace.gui.CouplingTransformDialog
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JPanel

class NetworkCouplingDialog(
    private val networkPanel: NetworkPanel,
    private val coupling: NetworkCoupling
) : StandardDialog() {

    /** An attribute as listed in one of the two boxes: its name and the type of value it carries. */
    internal class Choice<A : Attribute>(val attribute: A) {
        override fun toString() = "${attribute.simpleDescription} (${attribute.type.attributeTypeName})"
    }

    private val propertyEditor = AnnotatedPropertyEditor(listOf(coupling))

    internal val producerBox = JComboBox(offered(AttributeLookup.producers(coupling.source as AttributeContainer)))

    internal val consumerBox = JComboBox(offered(AttributeLookup.consumers(coupling.target as AttributeContainer)))

    /** The transforms as they would be applied. Copies, so that cancelling leaves the coupling's own untouched. */
    internal var chain: List<CouplingOperation<*, *>> = coupling.transforms.map { it.copy() }
        private set

    private val chainLabel = JLabel()

    internal val statusLabel = JLabel(" ")

    /** Whether the route shown is not the coupling's own any more. */
    private var routeEdited = false

    private val producer get() = (producerBox.selectedItem as Choice<*>).attribute as Producer

    private val consumer get() = (consumerBox.selectedItem as Choice<*>).attribute as Consumer

    init {
        title = "Edit ${coupling.displayName}"
        contentPane = JPanel(BorderLayout(0, Theme.componentGap)).apply {
            applyDialogPadding()
            add(propertyEditor, BorderLayout.NORTH)
            add(routePanel(), BorderLayout.CENTER)
            add(statusLabel, BorderLayout.SOUTH)
        }
        // A coupling restored with a route its ends no longer have starts on the first of each, to be applied by OK
        runCatching { choose(coupling.producer, coupling.consumer) }.onFailure { routeEdited = true }
        producerBox.addActionListener { endChosen() }
        consumerBox.addActionListener { endChosen() }
        refresh()
        addCommitTask { commit() }
        pack()
    }

    /** Every attribute there is to choose from, those a coupling ordinarily uses first. */
    private fun <A : Attribute> offered(all: List<A>): Array<Choice<A>> =
        all.sortedBy { !AttributeLookup.defaultVisibility(it.method) }.map { Choice(it) }.toTypedArray()

    private fun <A : Attribute> JComboBox<Choice<A>>.select(attribute: A) {
        selectedIndex = (0 until itemCount).first { getItemAt(it).attribute == attribute }
    }

    /** Choose what is sent and what receives it, as the user would from the two boxes. */
    internal fun choose(producer: Producer = this.producer, consumer: Consumer = this.consumer) {
        producerBox.select(producer)
        consumerBox.select(consumer)
    }

    private fun routePanel() = LabelledItemPanel().apply {
        border = Theme.sectionBorder("Route")
        addItem("Send", producerBox)
        addItem("Receive with", consumerBox)
        addItem("Transforms", JPanel(FlowLayout(FlowLayout.LEFT, Theme.componentGap, 0)).apply {
            add(chainLabel)
            add(JButton("Edit transforms...").apply { addActionListener { editTransforms() } })
        })
    }

    /**
     * A transform chain made for other ends is kept if it still fits the ones just chosen. Otherwise it is replaced
     * with the one a new coupling between them would get, or kept, to be fixed by hand, if there is none.
     */
    private fun endChosen() {
        routeEdited = true
        if (Coupling.chainError(producer, consumer, chain) != null) {
            NetworkCoupling.bridge(producer.type, consumer.type, consumer.baseObject)?.let { chain = it }
        }
        refresh()
    }

    private fun editTransforms() {
        CouplingTransformDialog(
            producer, consumer, chain,
            broadcastSizeHint = AttributeLookup.arraySize(consumer.baseObject),
            owner = this
        ) { edited ->
            chain = edited
            routeEdited = true
            refresh()
        }.apply {
            setLocationRelativeTo(this@NetworkCouplingDialog)
            isVisible = true
        }
    }

    private fun refresh() {
        chainLabel.text = chain.joinToString(" \u2192 ") { it.displayLabel }.ifEmpty { "None" }
        val error = Coupling.chainError(producer, consumer, chain)
        val warning = if (error == null) NetworkCoupling.sizeProblem(producer, consumer, chain) else null
        statusLabel.text = error ?: warning ?: " "
        statusLabel.foreground = if (error != null) Theme.errorText else Theme.warningText
        okButton.isEnabled = error == null
        pack()
    }

    private fun commit() {
        propertyEditor.commitChanges()
        if (!routeEdited) return
        val before = runCatching {
            NetworkCoupling.Route(coupling.producer, coupling.consumer, coupling.transforms)
        }.getOrNull()
        val after = NetworkCoupling.Route(producer, consumer, chain)
        coupling.setRoute(after)
        // A route that could not be resolved can't be gone back to
        if (before == null) return
        networkPanel.undoManager.addUndoableAction(
            description = "Edit coupling",
            undo = { coupling.setRoute(before) },
            redo = { coupling.setRoute(after) }
        )
    }
}
