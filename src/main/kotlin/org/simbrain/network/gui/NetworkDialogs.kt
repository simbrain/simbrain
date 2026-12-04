/** Network dialog factories, including dispatch of property editors for a captured selection. */
package org.simbrain.network.gui

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.simbrain.network.NetworkComponent
import org.simbrain.network.connections.ConnectionStrategy
import org.simbrain.network.connections.RandomWeightInitializer
import org.simbrain.network.core.*
import org.simbrain.network.gui.dialogs.LayeredNetworkCreationPanel
import org.simbrain.network.gui.dialogs.PercentExcitatoryPanel
import org.simbrain.network.gui.dialogs.SynapseAdjustmentPanel
import org.simbrain.network.gui.dialogs.createTestInputPanel
import org.simbrain.network.subnetworks.LayeredNetworkTemplate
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

fun NetworkPanel.showAddNeuronArrayDialog(sourceNeuronArray: NeuronArray) {
    NeuronArray.CreationTemplate().apply {
        numNodes = (sourceNeuronArray.size / 2).coerceAtLeast(1)
    }.createEditorDialog {
        addNeuronArray(sourceNeuronArray, it)
    }.also {
        it.title = "Add neuron array from ${sourceNeuronArray.displayName}"
    }.display()
}

internal fun NetworkPanel.addNeuronArray(
    sourceNeuronArray: NeuronArray,
    template: NeuronArray.CreationTemplate
): Pair<NeuronArray, WeightMatrix> {
    val targetNeuronArray = template.create()
    targetNeuronArray.shouldBePlaced = false
    val connector = WeightMatrix(sourceNeuronArray, targetNeuronArray)
    network.addNetworkModelAsync(targetNeuronArray, usePlacementManager = false)
    targetNeuronArray.setLocation(sourceNeuronArray.locationX, sourceNeuronArray.locationY - 400)
    network.addNetworkModelAsync(connector, usePlacementManager = false)
    undoManager.addUndoableAction(
        description = "Add neuron array from ${sourceNeuronArray.id}",
        undo = { network.deleteModels(listOf(connector, targetNeuronArray)) },
        redo = {
            network.addNetworkModel(targetNeuronArray, usePlacementManager = false, useAutoAssignedId = false)
            targetNeuronArray.setLocation(sourceNeuronArray.locationX, sourceNeuronArray.locationY - 400)
            network.addNetworkModel(connector, usePlacementManager = false, useAutoAssignedId = false)
            connector.afterRestore()
        }
    )
    return targetNeuronArray to connector
}

/**
 * Dialog for adding a convolution layer (target Tensor + ConvolutionConnector) from a source Tensor.
 */
fun NetworkPanel.showAddConvLayerDialog(sourceTensorLayer: TensorLayer) {
    val template = ConvLayerTemplate()
    template.createEditorDialog {
        addConvLayer(sourceTensorLayer, it)
    }.also {
        it.title = "Add conv layer from ${sourceTensorLayer.displayName}"
    }.display()
}

/**
 * Dialog for adding a pooling layer (target Tensor + PoolingConnector) from a source Tensor.
 */
fun NetworkPanel.showAddPoolLayerDialog(sourceTensorLayer: TensorLayer) {
    val template = PoolLayerTemplate()
    template.createEditorDialog {
        addPoolLayer(sourceTensorLayer, it)
    }.also {
        it.title = "Add pool layer from ${sourceTensorLayer.displayName}"
    }.display()
}

internal fun NetworkPanel.addConvLayer(sourceTensorLayer: TensorLayer, template: ConvLayerTemplate): Pair<TensorLayer, ConvolutionConnector> {
    val outputShape = sourceTensorLayer.shape.convOutputShape(
        template.kernelSize, template.stride, template.padding, template.numFilters
    )
    val targetTensorLayer = TensorLayer(outputShape)
    targetTensorLayer.activationFunction = template.activation
    targetTensorLayer.shouldBePlaced = false
    val connector = ConvolutionConnector(
        sourceTensorLayer, targetTensorLayer,
        template.kernelSize, template.numFilters, template.stride, template.padding
    )
    network.addNetworkModelAsync(targetTensorLayer, usePlacementManager = false)
    targetTensorLayer.setLocation(sourceTensorLayer.locationX, sourceTensorLayer.locationY - 400)
    network.addNetworkModelAsync(connector, usePlacementManager = false)
    undoManager.addUndoableAction(
        description = "Add conv layer from ${sourceTensorLayer.id}",
        undo = { network.deleteModels(listOf(targetTensorLayer)) },
        redo = {
            network.addNetworkModel(targetTensorLayer, usePlacementManager = false, useAutoAssignedId = false)
            targetTensorLayer.setLocation(sourceTensorLayer.locationX, sourceTensorLayer.locationY - 400)
            network.addNetworkModel(connector, usePlacementManager = false, useAutoAssignedId = false)
            connector.afterRestore()
        }
    )
    return targetTensorLayer to connector
}

internal fun NetworkPanel.addPoolLayer(sourceTensorLayer: TensorLayer, template: PoolLayerTemplate): Pair<TensorLayer, PoolingConnector> {
    val outputShape = sourceTensorLayer.shape.poolOutputShape(template.poolSize, template.stride)
    val targetTensorLayer = TensorLayer(outputShape)
    targetTensorLayer.shouldBePlaced = false
    val connector = PoolingConnector(sourceTensorLayer, targetTensorLayer, template.poolSize, template.stride, template.poolingType)
    network.addNetworkModelAsync(targetTensorLayer, usePlacementManager = false)
    targetTensorLayer.setLocation(sourceTensorLayer.locationX, sourceTensorLayer.locationY - 400)
    network.addNetworkModelAsync(connector, usePlacementManager = false)
    undoManager.addUndoableAction(
        description = "Add pool layer from ${sourceTensorLayer.id}",
        undo = { network.deleteModels(listOf(targetTensorLayer)) },
        redo = {
            network.addNetworkModel(targetTensorLayer, usePlacementManager = false, useAutoAssignedId = false)
            targetTensorLayer.setLocation(sourceTensorLayer.locationX, sourceTensorLayer.locationY - 400)
            network.addNetworkModel(connector, usePlacementManager = false, useAutoAssignedId = false)
            connector.afterRestore()
        }
    )
    return targetTensorLayer to connector
}

/**
 * Add a flatten layer: creates a NeuronArray sized to the source Tensor's total element count
 * and a FlattenConnector linking them. No dialog needed since the size is fully determined.
 */
fun NetworkPanel.addFlattenLayer(sourceTensorLayer: TensorLayer) {
    val flatSize = sourceTensorLayer.shape.size
    val targetArray = NeuronArray(flatSize)
    targetArray.shouldBePlaced = false
    val connector = FlattenConnector(sourceTensorLayer, targetArray)
    network.addNetworkModelAsync(targetArray, usePlacementManager = false)
    targetArray.setLocation(sourceTensorLayer.locationX, sourceTensorLayer.locationY - 400)
    network.addNetworkModelAsync(connector, usePlacementManager = false)
    undoManager.addUndoableAction(
        description = "Add flatten layer from ${sourceTensorLayer.id}",
        undo = { network.deleteModels(listOf(connector, targetArray)) },
        redo = {
            network.addNetworkModel(targetArray, usePlacementManager = false, useAutoAssignedId = false)
            targetArray.setLocation(sourceTensorLayer.locationX, sourceTensorLayer.locationY - 400)
            network.addNetworkModel(connector, usePlacementManager = false, useAutoAssignedId = false)
            connector.afterRestore()
        }
    )
}

/**
 * Template for convolution layer creation dialog.
 */
class ConvLayerTemplate : EditableObject {
    @UserParameter(label = "Filter size", description = "Spatial size of each filter", minimumValue = 1.0, order = 1)
    var kernelSize = 3

    @UserParameter(label = "Num filters", description = "Number of output filters", minimumValue = 1.0, order = 2)
    var numFilters = 8

    @UserParameter(label = "Stride", description = "Convolution stride", minimumValue = 1.0, order = 3)
    var stride = 1

    @UserParameter(
        label = "Padding",
        description = "Valid keeps the filter inside the input with no padding, while Same pads the input so the filter can extend beyond the original edges.",
        order = 4
    )
    var padding = Padding.SAME

    @UserParameter(label = "Activation", description = "Activation function for output tensor", order = 5)
    var activation = TensorActivation.RELU

    override val name = "Convolution layer"
}

/**
 * Template for pooling layer creation dialog.
 */
class PoolLayerTemplate : EditableObject {
    @UserParameter(label = "Pool size", description = "Spatial size of pooling window", minimumValue = 1.0, order = 1)
    var poolSize = 2

    @UserParameter(label = "Stride", description = "Pooling stride", minimumValue = 1.0, order = 2)
    var stride = 2

    @UserParameter(label = "Pooling type", description = "MAX or AVERAGE pooling", order = 3)
    var poolingType = PoolingType.MAX

    override val name = "Pooling layer"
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
        arrayOf(model.displayName, model.priority)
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
