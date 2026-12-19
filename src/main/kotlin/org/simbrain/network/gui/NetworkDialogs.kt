/** Network dialog factories, including dispatch of property editors for a captured selection. */
package org.simbrain.network.gui

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import org.simbrain.network.NetworkComponent
import org.simbrain.network.connections.ConnectionStrategy
import org.simbrain.network.connections.RandomWeightInitializer
import org.simbrain.network.core.*
import org.simbrain.network.gui.dialogs.CnnCreationPanel
import org.simbrain.network.gui.dialogs.LayeredNetworkCreationPanel
import org.simbrain.network.gui.dialogs.PercentExcitatoryPanel
import org.simbrain.network.gui.dialogs.SynapseAdjustmentPanel
import org.simbrain.network.gui.dialogs.createTestInputPanel
import org.simbrain.network.subnetworks.ConvolutionalNeuralNetwork
import org.simbrain.network.subnetworks.LayeredNetworkTemplate
import org.simbrain.network.subnetworks.Subnetwork
import org.simbrain.network.gui.dialogs.text.TextDialog
import org.simbrain.network.gui.nodes.SynapseGroupNode
import org.simbrain.network.gui.nodes.TextNode
import org.simbrain.network.llm.LanguageModel
import org.simbrain.network.llm.obtainWeightsInteractive
import org.simbrain.util.*
import org.simbrain.util.piccolo.SceneGraphBrowser
import org.simbrain.util.propertyeditor.AnnotatedPropertyEditor
import org.simbrain.util.propertyeditor.EditableObject
import org.simbrain.util.propertyeditor.objectWrapper
import org.simbrain.util.propertyeditor.wrapperWidget
import org.simbrain.util.widgets.ShowHelpAction
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.*
import javax.swing.event.ListSelectionListener
import javax.swing.table.DefaultTableModel

fun NetworkPanel.showTextPropertyDialog(textNodes: Collection<TextNode>) {
    TextDialog(textNodes.map { it.textObject }.distinct()).apply {
        setLocationRelativeTo(this@showTextPropertyDialog)
        isVisible = true
    }
}

/** Describes exactly the property dialogs opened by [showEditDialogsForSelectedModels]. */
fun NetworkPanel.describeEditSelectedModels(): Pair<String?, String> =
    SelectionEditPlan(selectionManager.selectedModels).description

fun NetworkPanel.showEditDialogsForSelectedModels() {
    val plan = SelectionEditPlan(selectionManager.selectedModels)
    // Build every dialog before showing any modal window, preserving the original selection.
    plan.createDialogs(this).forEach { it.display() }
}

/**
 * The dialog for creating a model of [type]: it shows the properties of the type's template, and on OK makes the
 * model and adds it to the network, where the addition can be undone. If the model can't be made from what was
 * entered, the dialog says why and stays open, so that it can be corrected.
 *
 * @param reportProblem shows the user why a model could not be made
 */
fun NetworkPanel.createModelCreationDialog(
    type: NetworkModelType,
    reportProblem: (String) -> Unit = { showMessage(it, MessageKind.ERROR) }
): StandardDialog {
    val template = type.newTemplate()
    val dialog = StandardDialog()
    // Centered again on the canvas after a change of size, since growing in place can push the buttons off screen
    val editor = templateEditor(template) {
        dialog.pack()
        dialog.setLocationRelativeTo(this)
    }
    var model: NetworkModel? = null
    return dialog.apply {
        contentPane = editor.component
        title = "Create ${type.label}"
        setClosingCheck {
            model = modelFrom(template, editor, type, reportProblem)
            model != null
        }
        addCommitTask {
            // Started here rather than queued, so the model is in the network when the dialog closes
            model?.let { launch(start = CoroutineStart.UNDISPATCHED) { addWithUndo(listOf(it), "Add ${type.label}") } }
        }
        type.helpUrl?.let { addButton(JButton(ShowHelpAction(it))) }
    }
}

/**
 * What a creation dialog shows for a template.
 *
 * @param commit sets on the template what was entered in [component]. It throws an [IllegalArgumentException], with
 * a message for the user, if what was entered can't be used.
 */
private class TemplateEditor(val component: JPanel, val commit: () -> Unit)

/**
 * The editor for [template]: the property editor, except for a template with a setting it can't show.
 *
 * @param onResize called when the editor has changed size, for the dialog to fit itself to it
 */
private fun templateEditor(template: NetworkModelTemplate, onResize: () -> Unit): TemplateEditor = when (template) {
    is LayeredNetworkTemplate -> LayeredNetworkCreationPanel(template, onResize).let { TemplateEditor(it, it::commit) }
    is ConvolutionalNeuralNetwork.CreationTemplate -> CnnCreationPanel(template).let { TemplateEditor(it, it::commit) }
    else -> AnnotatedPropertyEditor(listOf(template)).let { editor -> TemplateEditor(editor) { editor.commitChanges() } }
}

/**
 * The model that [template] describes once it holds what was entered in [editor], or null, with the reason given to
 * [reportProblem], if it can't be made.
 */
private fun NetworkPanel.modelFrom(
    template: NetworkModelTemplate,
    editor: TemplateEditor,
    type: NetworkModelType,
    reportProblem: (String) -> Unit
): NetworkModel? {
    fun turnedDown(e: RuntimeException): NetworkModel? {
        reportProblem(e.message ?: "The ${type.label} could not be created.")
        return null
    }
    return try {
        editor.commit()
        // Asking for weights is for a dialog to do, which the template leaves alone
        if (template is LanguageModel.CreationTemplate) {
            template.create("").takeIf { it.obtainWeightsInteractive(network) }
        } else {
            template.create(network)
        }
    } catch (e: IllegalArgumentException) {
        turnedDown(e)
    } catch (e: IllegalStateException) {
        turnedDown(e)
    }
}

/**
 * The actions that add to [source] a model of each kind in [attachedModelTypes] that can start from it, for the
 * context menu of its node. A kind with settings to choose opens a dialog for them first.
 */
fun NetworkPanel.attachedModelActions(source: NetworkModel): List<AbstractAction> =
    attachedModelTypes.filter { it.sourceType.isInstance(source) }.map { type ->
        createAction(name = "Add ${type.label}" + if (type.hasSettings) "..." else "") {
            if (type.hasSettings) {
                // Actions of the panel run off the event thread, which is where a dialog has to be built
                withContext(Dispatchers.Swing) {
                    createAttachedModelDialog(type, source)?.display(parent = this@attachedModelActions)
                }
            } else {
                addAttachedModel(type, source)
            }
        }
    }

/**
 * The dialog for adding to [source] a model of [type]: it shows the settings of the type's template, and on OK makes
 * the model with what connects it to the source and adds both, where the addition can be undone. If they can't be
 * made from what was entered, the dialog says why and stays open.
 *
 * @param reportProblem shows the user why the model could not be made
 * @return the dialog, or null if a model of this type can't start from [source]
 */
fun NetworkPanel.createAttachedModelDialog(
    type: AttachedModelType<*>,
    source: NetworkModel,
    reportProblem: (String) -> Unit = { showMessage(it, MessageKind.ERROR) }
): StandardDialog? {
    val creation = type.startingFrom(source) ?: return null
    val editor = AnnotatedPropertyEditor(listOf(creation.template))
    var models: List<NetworkModel>? = null
    return StandardDialog(editor).apply {
        title = "Add ${type.label} from ${source.displayName}"
        setClosingCheck {
            editor.commitChanges()
            models = attachedModels(creation, type, reportProblem)
            models != null
        }
        addCommitTask {
            // Started here rather than queued, so the models are in the network when the dialog closes
            models?.let { launch(start = CoroutineStart.UNDISPATCHED) { addWithUndo(it, attachedModelDescription(type, source)) } }
        }
    }
}

/**
 * Add what [type] makes from [source] with its settings as they are, as one step that can be undone. The models are
 * made once nothing else can change the network, since making them hooks them to [source], and none are made if
 * [source] has left the network by then.
 *
 * @param reportProblem shows the user why the models could not be made
 * @return the models that went in
 */
suspend fun NetworkPanel.addAttachedModel(
    type: AttachedModelType<*>,
    source: NetworkModel,
    reportProblem: (String) -> Unit = { showMessage(it, MessageKind.ERROR) }
): List<NetworkModel> {
    val creation = type.startingFrom(source) ?: return emptyList()
    return makeAndAddWithUndo(attachedModelDescription(type, source)) {
        if (network.holds(source)) attachedModels(creation, type, reportProblem).orEmpty() else emptyList()
    }
}

/** Whether [model] is in the network, on its own or inside a subnetwork. */
private fun Network.holds(model: NetworkModel) =
    model in allModels || allModels.any { it is Subnetwork && model in it.modelList.all }

private fun attachedModelDescription(type: AttachedModelType<*>, source: NetworkModel) =
    "Add ${type.label} from ${source.id}"

/** What [creation] makes, or null, with the reason given to [reportProblem], if it can't be made. */
private fun attachedModels(
    creation: AttachedCreation,
    type: AttachedModelType<*>,
    reportProblem: (String) -> Unit
): List<NetworkModel>? = try {
    creation.create()
} catch (e: IllegalArgumentException) {
    reportProblem(e.message ?: "The ${type.label} could not be created.")
    null
}

fun NetworkPanel.createNeuronCollectionDialog(neuronGroup: NeuronCollection) = neuronGroup.createEditorDialog()

/**
 * Display the provided network in a dialog
 *
 * @param network the model network to show
 */
fun showNetwork(networkComponent: NetworkComponent) {
    // TODO: Creation outside of desktop lacks menus
    val frame = JFrame()
    val np = NetworkPanel(networkComponent)
    // component?.getDesktop()?.addInternalFrame(frame)
    // np.initScreenElements()
    frame.contentPane = np
    frame.preferredSize = Dimension(500, 500)
    frame.pack()
    frame.isVisible = true
    frame.addWindowListener(object : WindowAdapter() {
        override fun windowClosing(we: WindowEvent) {
            System.exit(0)
        }
    })
    // System.out.println(np.debugString());
}

fun NetworkPanel.showPiccoloDebugger() {
    StandardDialog().apply {
        contentPane = SceneGraphBrowser(canvas.root)
        title = "Piccolo scenegraph browser"
        isModal = false
        pack()
        setLocationRelativeTo(null)
        isVisible = true
    }
}

/**
 * Shows a dialog that allows the user to send inputs from a [SimbrainDataTable] to the provided neurons.
 */
fun showInputPanel(neurons: List<Neuron>) {
    createTestInputPanel(neurons).displayInDialog()
}

fun SynapseGroupNode.getDialog(): StandardDialog {

    val dialog = StandardDialog().also { it.okButton.isVisible = false; it.cancelButton.isVisible = false }
    val tabbedPane = JTabbedPane()


    val synapsesEditor = AnnotatedPropertyEditor(synapseGroup.synapses)
    val connectionStrategyPanel = ConnectionStrategyPanel(synapseGroup.connectionStrategy)
    val matrixViewer = WeightMatrixViewer(synapseGroup.source.neuronList, synapseGroup.target.neuronList)

    val weightInitializer = synapseGroup.connectionStrategy.weightInitializer
    val (exRandomizer, inRandomizer) = if (weightInitializer is RandomWeightInitializer) {
        weightInitializer.exRandomizer to weightInitializer.inRandomizer
    } else {
        synapseGroup.weightRandomizer to synapseGroup.weightRandomizer
    }
    val synapseAdjustmentPanel = SynapseAdjustmentPanel(
        synapseGroup.synapses,
        synapseGroup.weightRandomizer,
        exRandomizer,
        inRandomizer,
        onEdit = { networkPanel.networkComponent.markChanged() }
    ) {
        synapsesEditor.refreshValues()
        matrixViewer.refreshValues()
        connectionStrategyPanel.percentExcitatoryPanel.setPercentExcitatory(synapseGroup.synapses.percentExcitatory())
    }

    // Synapse groups report an update every iteration; recomputing the panel's statistics each time would load the EDT
    synapseGroup.events.updated.onUi(dialog.viewScope) {
        synapseAdjustmentPanel.fullUpdate()
    }

    val synapsesEditorApplyPanel = synapsesEditor.createApplyPanel {
        commitChanges()
        synapseAdjustmentPanel.fullUpdate()
        matrixViewer.refreshValues()
        connectionStrategyPanel.percentExcitatoryPanel.setPercentExcitatory(synapseGroup.synapses.percentExcitatory())
    }

    val connectionStrategyApplyPanel = connectionStrategyPanel.createApplyPanel {
        commitChanges()
        synapseGroup.connectionStrategy = connectionStrategy
        synapseGroup.applyConnectionStrategy()
        synapseAdjustmentPanel.fullUpdate()
        synapsesEditor.refreshValues()
        matrixViewer.refreshValues()
    }

    val matrixViewerApplyPanel = matrixViewer.createApplyPanel {
        commitChanges()
        synapseAdjustmentPanel.fullUpdate()
        synapsesEditor.refreshValues()
        connectionStrategyPanel.percentExcitatoryPanel.setPercentExcitatory(synapseGroup.synapses.percentExcitatory())
    }

    dialog.contentPane = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.PAGE_AXIS)
        add(tabbedPane)
        tabbedPane.addTab("Weights", synapseAdjustmentPanel)
        tabbedPane.addTab("Update rule", synapsesEditorApplyPanel)
        tabbedPane.addTab("Connection strategy", connectionStrategyApplyPanel)
        tabbedPane.add("Weight matrix", matrixViewerApplyPanel)
    }

    return dialog
}

fun NetworkPanel.showUndoHistoryDialog() {
    buildUndoHistoryDialog().display()
}

fun NetworkPanel.buildUndoHistoryDialog(): StandardDialog {
    val dialog = StandardDialog(JFrame.getFrames().firstOrNull(), "Undo / redo history")

    val undoListModel = DefaultListModel<String>().apply {
        addAll(undoManager.undoStack.reversed().mapIndexed { index, action ->
            "${index + 1}. ${action.description}"
        })
    }

    val redoListModel = DefaultListModel<String>().apply {
        addAll(undoManager.redoStack.reversed().mapIndexed { index, action ->
            "${index + 1}. ${action.description}"
        })
    }

    val undoJList = JList(undoListModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        if (model.size > 0) {
            selectedIndex = 0
        }
    }

    val redoJList = JList(redoListModel).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        if (undoJList.selectedIndex == -1 && model.size > 0) {
            selectedIndex = 0
        }
    }

    val goToButton = JButton("Go to selected point").apply {
        isEnabled = undoJList.selectedIndex != -1 || redoJList.selectedIndex != -1
        addActionListener {
            val undoIndex = undoJList.selectedIndex
            val redoIndex = redoJList.selectedIndex
            if (undoIndex != -1) {
                this@buildUndoHistoryDialog.launch {
                    repeat(undoIndex + 1) { undoManager.undo() }
                    dialog.dispose()
                }
            } else if (redoIndex != -1) {
                this@buildUndoHistoryDialog.launch {
                    repeat(redoIndex + 1) { undoManager.redo() }
                    dialog.dispose()
                }
            }
        }
    }

    val listSelectionListener = ListSelectionListener { e ->
        if (e.source === undoJList && !e.valueIsAdjusting && undoJList.selectedIndex != -1) {
            redoJList.clearSelection()
        } else if (e.source === redoJList && !e.valueIsAdjusting && redoJList.selectedIndex != -1) {
            undoJList.clearSelection()
        }
        goToButton.isEnabled = undoJList.selectedIndex != -1 || redoJList.selectedIndex != -1
    }

    undoJList.addListSelectionListener(listSelectionListener)
    redoJList.addListSelectionListener(listSelectionListener)

    val undoPanel = JPanel(BorderLayout(0, Theme.tightGap)).apply {
        add(JLabel("Undo stack (${undoListModel.size()} items)"), BorderLayout.NORTH)
        add(JScrollPane(undoJList), BorderLayout.CENTER)
    }

    val redoPanel = JPanel(BorderLayout(0, Theme.tightGap)).apply {
        add(JLabel("Redo stack (${redoListModel.size()} items)"), BorderLayout.NORTH)
        add(JScrollPane(redoJList), BorderLayout.CENTER)
    }

    val splitPane = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, undoPanel, redoPanel).apply {
        resizeWeight = 0.5
        preferredSize = Dimension(600, 400)
    }

    dialog.contentPane = splitPane
    dialog.addButton(goToButton)
    dialog.setAsDoneDialog()
    return dialog
}

fun NetworkPanel.showPriorityTableDialog() {
    val dialog = StandardDialog()
    dialog.title = "Network model priorities"

    val allModels = network.allModels.sortedBy { it.priority }

    val columnNames = arrayOf("Display name", "Priority")
    val data = allModels.map { model ->
        arrayOf<Any>(model.displayName, model.priority)
    }.toTypedArray()

    val tableModel = object : DefaultTableModel(data, columnNames) {
        override fun getColumnClass(column: Int): Class<*> {
            return when (column) {
                0 -> String::class.java
                1 -> Integer::class.java
                else -> Any::class.java
            }
        }

        override fun isCellEditable(row: Int, column: Int): Boolean {
            return column == 1 // Only priority column is editable
        }

        override fun setValueAt(aValue: Any?, row: Int, column: Int) {
            if (column == 1 && aValue != null) {
                try {
                    val priority = when (aValue) {
                        is Int -> aValue
                        is String -> aValue.toInt()
                        else -> aValue.toString().toInt()
                    }
                    super.setValueAt(priority, row, column)
                } catch (e: NumberFormatException) {
                    // Invalid number, don't update the table
                    super.setValueAt(getValueAt(row, column), row, column) // Keep original value
                }
            }
        }
    }

    val table = JTable(tableModel).apply {
        setRowSelectionAllowed(true)
        setColumnSelectionAllowed(false)
        setCellSelectionEnabled(true)
        gridColor = Theme.divider
        autoCreateRowSorter = true

        // Custom cell editor for priority column that selects all text on focus
        val priorityEditor = object : DefaultCellEditor(JTextField()) {
            override fun getTableCellEditorComponent(
                table: JTable?,
                value: Any?,
                isSelected: Boolean,
                row: Int,
                column: Int
            ): java.awt.Component {
                val textField = super.getTableCellEditorComponent(table, value, isSelected, row, column) as JTextField
                textField.selectAll()
                return textField
            }
        }

        // Set the custom editor for the priority column (column 1)
        columnModel.getColumn(1).cellEditor = priorityEditor
    }

    val scrollPane = JScrollPane(table)
    scrollPane.preferredSize = Dimension(400, 300)

    dialog.contentPane = scrollPane

    // Add commit task to save priority changes when dialog is closed with OK
    dialog.addCommitTask {
        for (row in 0 until tableModel.rowCount) {
            val newPriority = tableModel.getValueAt(row, 1) as Int
            allModels[row].priority = newPriority
        }
    }

    dialog.display()
}

fun NetworkPanel.showNetworkDebugInfoDialog() {
    val sb = StringBuilder()

    fun loc(model: LocatableModel) = "(${model.location.x.toInt()}, ${model.location.y.toInt()})"

    fun appendModel(model: NetworkModel, indent: String = "") {
        val type = model::class.simpleName ?: "Unknown"
        val name = model.displayName
        val line = buildString {
            append("$indent[$type] $name")
            when (model) {
                is NeuronArray -> {
                    append("  shape: ${model.shapeString}")
                    append("  loc: ${loc(model)}")
                }
                is TensorLayer -> {
                    append("  shape: ${model.shape}")
                    append("  loc: ${loc(model)}")
                }
                is NeuronCollection -> {
                    append("  neurons: ${model.neuronList.size}")
                    append("  loc: ${loc(model)}")
                }
                is WeightMatrix -> {
                    append("  shape: ${model.weights.nrow()} x ${model.weights.ncol()}")
                }
                is SynapseGroup -> {
                    append("  synapses: ${model.size()}")
                }
                is TensorConnector -> {
                    append("  ${model::class.simpleName}")
                }
                is NetworkTextObject -> {
                    val preview = model.text.replace('\n', ' ').take(40)
                    append("  \"$preview\"")
                    append("  loc: ${loc(model)}")
                }
                is Connector -> {
                    // generic fallback for other Connector subclasses
                }
                is Neuron -> {
                    append("  rule: ${model.type}")
                    append("  loc: ${loc(model)}")
                }
            }
        }
        sb.appendLine(line)
        if (model is NetworkDebugInfoProvider) {
            model.appendNetworkDebugInfo(sb, "$indent  ")
        }
    }

    sb.appendLine("=== Network debug info ===")
    sb.appendLine("Time: ${network.timeLabel}  |  Time step: ${network.timeStep}")
    sb.appendLine()

    val freeNeurons = network.freeNeurons.toList()
    val freeSynapses = network.freeSynapses.toList()
    val otherModels = network.allModels.filter { it !is Neuron && it !is Synapse }

    sb.appendLine("--- Models (${network.allModels.size}) ---")
    otherModels.forEach { model ->
        appendModel(model)
        if (model is org.simbrain.network.subnetworks.Subnetwork) {
            model.modelList.all.forEach { child -> appendModel(child, "  ") }
        }
    }

    if (freeNeurons.isNotEmpty()) {
        sb.appendLine()
        sb.appendLine("--- Free neurons (${freeNeurons.size}) ---")
        freeNeurons.forEach { appendModel(it) }
    }

    if (freeSynapses.isNotEmpty()) {
        sb.appendLine()
        sb.appendLine("--- Free synapses (${freeSynapses.size}) ---")
        freeSynapses.forEach { appendModel(it) }
    }

    showText(sb.toString(), "Network debug info")
}

class ConnectionStrategyPanel(connectionStrategy: ConnectionStrategy) : JPanel() {

    val strategySelector = objectWrapper("Connection strategy", connectionStrategy)
    val connectionStrategy get() = strategySelector.editingObject
    val editor = AnnotatedPropertyEditor(strategySelector)
    val percentExcitatoryPanel = PercentExcitatoryPanel(connectionStrategy.percentExcitatory)

    init {
        add(editor)
        val widget = editor.wrapperWidget

        fun updatePanel(value: Any?) {
            if (value is ConnectionStrategy) {
                val itemPanel = editor.defaultLabelledItemPanel
                if (value.usesPolarity) {
                    itemPanel.addItem(percentExcitatoryPanel)
                } else {
                    itemPanel.remove(percentExcitatoryPanel)
                }
            }
        }

        widget.events.valueChanged.on {
            updatePanel(widget.value)
        }

        updatePanel(widget.value)
    }


    fun commitChanges(): Boolean {
        editor.commitChanges()
        connectionStrategy.percentExcitatory = percentExcitatoryPanel.getPercentAsProbability() * 100
        return true
    }

}
