/**
 * The training dialogs for supervised and unsupervised subnetworks, and the data set panels they are built from.
 * The supervised dialog's run controls and statistics are the shared ones in TrainerGuiComponents.kt.
 */
package org.simbrain.network.gui.dialogs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import net.miginfocom.swing.MigLayout
import org.simbrain.network.NetworkComponent
import org.simbrain.network.core.Network
import org.simbrain.network.gui.NetworkPanel
import org.simbrain.network.gui.addSubnetworkAction
import org.simbrain.network.gui.nodes.subnetworkNodes.BackpropNetworkNode
import org.simbrain.network.subnetworks.*
import org.simbrain.network.trainers.RowGrouping
import org.simbrain.network.trainers.SupervisedNetwork
import org.simbrain.network.trainers.TrainingDataset
import org.simbrain.network.trainers.UnsupervisedNetwork
import org.simbrain.util.*
import org.simbrain.util.table.*
import org.simbrain.util.widgets.ToggleButton
import java.awt.Cursor
import java.awt.Dialog
import java.awt.Dimension
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.*
import javax.swing.event.TableModelListener

fun TrainingDataset.createDataSetPanel(
    parentDialog: StandardDialog? = null,
    rowGrouping: () -> RowGrouping? = { null },
    sequenceLength: () -> Int? = { null },
    rowsPerEdit: () -> Int = { 1 },
    editUnitName: String = "row",
    applyAction: suspend DataSetPanel.(selectedRow: Int) -> Unit
): DataSetPanel {

    fun createDataFrame(
        data: List<DoubleArray>,
        rowNames: List<String>?,
        columnNames: List<String>?,
        expectedColumnCount: Int
    ): BasicDataFrame {
        // Always create explicit columns to simplify logic
        val columns = (0 until expectedColumnCount).map { i ->
            val columnName = columnNames?.getOrNull(i) ?: "Column ${i + 1}"
            Column(columnName, Column.DataType.DoubleType)
        }.toMutableList()
        
        return BasicDataFrame(
            data.map { it.map { value -> value as Any? }.toMutableList() }.toMutableList(), 
            columns
        ).also { dataFrame ->
            rowNames?.let { names -> dataFrame.rowNames = names }
            // No need to set columnNames again since we already set them in the Column objects
        }
    }
    
    val inputDataFrame = createDataFrame(inputs, inputRowNames, inputColumnNames, inputSize)
    val targetDataFrame = createDataFrame(targets, targetRowNames, targetColumnNames, targetSize)

    return DataSetPanel(
        inputDataFrame,
        targetDataFrame,
        applyAction = applyAction,
        parentDialog = parentDialog,
        rowGrouping = rowGrouping,
        sequenceLength = sequenceLength,
        rowsPerEdit = rowsPerEdit,
        editUnitName = editUnitName
    )
}

/** Checkbox controlling whether "Apply inputs" steps the selection to the next row. */
fun autoAdvanceCheckbox() = JCheckBox("Auto advance").apply {
    isSelected = true
    toolTipText = "After applying a row's inputs, move the selection to the next row, so repeated clicks step through the data"
}

fun SimbrainTablePanel.applyCommonTrainerAttributes(parentDialog: StandardDialog? = null) {
    addAction(table.importCSVAction(parentComponent = parentDialog))
    addAction(table.exportCsv(parentComponent = parentDialog))
    addAction(table.randomizeAction)
    addAction(table.showBoxPlotAction)
    addAction(table.createShowMatrixPlotAction())
    preferredSize = Dimension(400, 250)
}

class DataSetPanel(
    val inputDataFrame: BasicDataFrame,
    val targetDataFrame: BasicDataFrame,
    applyAction: suspend DataSetPanel.(selectedRow: Int) -> Unit,
    parentDialog: StandardDialog? = null,
    private val rowGrouping: () -> RowGrouping? = { null },
    private val sequenceLength: () -> Int? = { null },
    rowsPerEdit: () -> Int = { 1 },
    editUnitName: String = "row"
): JPanel() {

    val rowErrorJLabel = JLabel("")

    /**
     * Show the loss for [row], naming the row since auto advance will already have moved the selection past it.
     * The label is kept short; the tooltip says which loss function produced the number.
     */
    fun showRowError(row: Int, lossName: String, loss: Double) {
        rowErrorJLabel.text = "Row ${inputDataFrame.getRowName(row)} error: ${loss.format(4)}"
        rowErrorJLabel.toolTipText = "<html>$lossName error for the most recently applied row: the network's output<br>" +
            "compared with that row's target. This is not the dataset-wide training error.</html>"
    }
    
    // Callback for when row counts change
    var onRowCountChanged: ((inputRowCount: Int, targetRowCount: Int) -> Unit)? = null

    val inputs = SimbrainTablePanel(inputDataFrame, false).apply {
        applyCommonTrainerAttributes(parentDialog)
        toolbar.addSeparator()
        val advanceRowCheckbox = autoAdvanceCheckbox()
        toolbar.add(
            table.createApplyAction("Apply inputs") {
                applyAction(it)
                if (advanceRowCheckbox.isSelected) {
                    incrementSelectedRow()
                }
            }
        )
        toolbar.add(advanceRowCheckbox)
        toolbar.addSeparator()
        toolbar.add(rowErrorJLabel)
    }

    val targets = SimbrainTablePanel(targetDataFrame, false).apply {
        applyCommonTrainerAttributes(parentDialog)
    }

    val addRemoveRows = AddRemoveRows(listOf(inputs.table, targets.table), rowsPerEdit, editUnitName)

    /** Explains what the bands mean; there is nothing to say when the rows are independent examples. */
    private val groupingCaption = JLabel().apply {
        font = Theme.label
        foreground = Theme.mutedText
    }

    init {
        // Both tables band off the same row index, so inputs and targets read as one sequence rather than
        // as two separately striped grids.
        listOf(inputs.table, targets.table).forEach {
            it.rowGroupSize = { rowGrouping()?.size }
            it.sequenceSize = sequenceLength
        }

        layout = MigLayout("ins 8, gap 12px 6px")
        add(Theme.sectionLabel("Inputs"))
        add(Theme.sectionLabel("Targets"), "wrap")
        add(inputs, "grow, push")
        add(targets, "grow, push, wrap")
        add(groupingCaption, "span, wrap, gaptop 4")
        add(JLabel("Edit ${if (editUnitName == "row") "rows" else "sequences"}:"), "split 2, gaptop 8")
        add(addRemoveRows)

        refreshRowGrouping()

        // Listen for table model changes to update validation
        val tableModelListener = TableModelListener {
            onRowCountChanged?.invoke(inputDataFrame.rowCount, targetDataFrame.rowCount)
        }
        
        inputDataFrame.addTableModelListener(tableModelListener)
        targetDataFrame.addTableModelListener(tableModelListener)
    }

    /**
     * Redraw the bands after whatever determines the grouping has changed. The tables read the size
     * themselves at paint time; only the caption and the repaint have to be prompted.
     */
    fun refreshRowGrouping() {
        val grouping = rowGrouping()
        val sequences = sequenceLength()?.let { "Heavier lines every $it rows divide independent sequences." }
        val text = listOfNotNull(grouping?.caption, sequences).joinToString(" ")
        // Wrapped to the width of the tables it describes. Left as one line, a caption this long sets the
        // dialog's width by itself and leaves the tables swimming in it.
        val wrapWidth = (inputs.preferredSize.width + targets.preferredSize.width).coerceAtLeast(MIN_CAPTION_WIDTH)
        groupingCaption.text = if (text.isEmpty()) "" else "<html><body style='width:${wrapWidth}px'>$text"
        groupingCaption.isVisible = text.isNotEmpty()
        listOf(inputs, targets).forEach { it.repaint() }
        revalidate()
    }

    companion object {
        private const val MIN_CAPTION_WIDTH = 400
    }

}


/**
 * Why training on these tables cannot start, or null when each set has as many input rows as target rows.
 */
fun rowCountMismatch(training: DataSetPanel, testing: DataSetPanel): String? {
    val trainingInputs = training.inputDataFrame.rowCount
    val trainingTargets = training.targetDataFrame.rowCount
    val testingInputs = testing.inputDataFrame.rowCount
    val testingTargets = testing.targetDataFrame.rowCount
    val trainingValid = trainingInputs == trainingTargets
    val testingValid = testingInputs == testingTargets
    return when {
        trainingValid && testingValid -> null
        !trainingValid && !testingValid ->
            "Cannot train: training data ($trainingInputs inputs, $trainingTargets targets) and testing data " +
                "($testingInputs inputs, $testingTargets targets) have mismatched row counts. All tables must " +
                "have matching row counts."
        !trainingValid ->
            "Cannot train: training data has $trainingInputs input rows and $trainingTargets target rows. " +
                "Row counts must match."
        else ->
            "Cannot train: testing data has $testingInputs input rows and $testingTargets target rows. " +
                "Row counts must match."
    }
}

/**
 * Generic training dialog for supervised learning.
 */
context(NetworkPanel)
fun SupervisedNetwork.getSupervisedTrainingDialog(): StandardDialog {
    val supervisedNetwork = this
    val parentWindow = SwingUtilities.getWindowAncestor(this@NetworkPanel)
    return StandardDialog(parentWindow as? JFrame, "Train network").apply {

        isModal = true
        isAlwaysOnTop = false  // Ensure this is not always on top
        modalityType = Dialog.ModalityType.APPLICATION_MODAL
        
        // Ensure proper focus management for child dialogs
        addWindowFocusListener(object : WindowAdapter() {
            override fun windowGainedFocus(e: WindowEvent?) {
                // When this dialog gains focus, ensure it stays in front
                toFront()
            }
        })

        // Run training algorithm
        val runControls = JPanel()
        runControls.layout = MigLayout("ins 0, gap 0px 8px")
        val trainer = supervisedNetwork.createTrainer(network)
        val trainerControls = trainer.createControls(this@NetworkPanel)

        suspend fun DataSetPanel.commonApplyAction(selectedRow: Int) {
            with(network) {
                inputLayer.setActivations(inputDataFrame.getRow<Double>(selectedRow).toDoubleArray())
                this@SupervisedNetwork.forwardPass()
                trainerConfig.lossFunction.scalarLoss(
                    outputLayer.activations,
                    targetDataFrame.getRow<Double>(selectedRow).toDoubleArray().toColumnVector()
                ).also { showRowError(selectedRow, trainerConfig.lossFunction.shortName, it) }
            }
        }

        val bpttConfig = (supervisedNetwork as? BPTTNetwork)?.trainerConfig

        fun createDataSetPanel(dataSet: TrainingDataset) = dataSet.createDataSetPanel(
            this@apply,
            rowGrouping = { trainerConfig.rowGrouping },
            sequenceLength = { bpttConfig?.sequenceLength },
            rowsPerEdit = { bpttConfig?.sequenceLength ?: 1 },
            editUnitName = if (bpttConfig == null) "row" else "sequence"
        ) { selectedRow ->
            commonApplyAction(
                selectedRow
            )
        }

        val trainingDataSetPanel = createDataSetPanel(trainingSet)
        val testingDataSetPanel = createDataSetPanel(testingSet)

        // Set up validation callbacks
        fun updateOverallValidation() {
            trainerControls.blockedReason = rowCountMismatch(trainingDataSetPanel, testingDataSetPanel)
        }
        
        trainingDataSetPanel.onRowCountChanged = { _, _ ->
            updateOverallValidation()
        }
        
        testingDataSetPanel.onRowCountChanged = { _, _ ->
            updateOverallValidation()
        }
        
        // Initial validation check
        updateOverallValidation()

        trainerControls.onTrainerConfigEdited = {
            listOf(trainingDataSetPanel, testingDataSetPanel).forEach { it.refreshRowGrouping() }
        }

        fun DataSetPanel.exportMatrixDataSet() = TrainingDataset(
            inputs.table.model.get2DDoubleList().toMutableListOfLists(),
            targets.table.model.get2DDoubleList().toMutableListOfLists(),
            inputSize = inputDataFrame.columnNames.size,
            targetSize = targetDataFrame.columnNames.size,
            inputRowNames = inputDataFrame.rowNames.map { it.toString() } as List<String>?,
            targetRowNames = targetDataFrame.rowNames.map { it.toString() } as List<String>?,
            inputColumnNames = inputDataFrame.columnNames,
            targetColumnNames = targetDataFrame.columnNames
        )

        fun syncDataSet() {
            trainingSet = trainingDataSetPanel.exportMatrixDataSet()
            testingSet = testingDataSetPanel.exportMatrixDataSet()
        }

        val dataSetTabPane = JTabbedPane().apply {
            addTab("Training data", trainingDataSetPanel)
            // Networks that never evaluate a testing set, such as a recurrent one whose output depends
            // on the sequence preceding each row, would otherwise offer a tab that is never read.
            if (trainerConfig.testConfiguration.enabled) {
                addTab("Testing data", testingDataSetPanel)
            }
        }

        trainer.events.beginTraining.on(Dispatchers.Default) { syncDataSet() }
        runControls.add(trainerControls, "span, growx, wrap")
        runControls.add(dataSetTabPane, "grow, push, wrap")

        addCommitTask { syncDataSet() }

        contentPane = runControls

        setAsDoneDialog()
    }
}

context(NetworkPanel)
fun getUnsupervisedTrainingPanel(unsupervisedNetwork: UnsupervisedNetwork, trainAction: context(Network)() -> Unit = {}): StandardDialog {
    val parentWindow = SwingUtilities.getWindowAncestor(this@NetworkPanel)
    return StandardDialog(parentWindow as? JFrame, "Train network").apply dialog@ {

        isModal = true

        val mainPanel = JPanel().apply {
            layout = MigLayout("gap 0px 0px, ins 15")
        }

        val trainer = unsupervisedNetwork.trainer
        
        // Track the training job so we can cancel it when dialog closes
        var trainingJob: Job? = null

        val runControls = JPanel().apply { layout = MigLayout("nogrid") }

        val stepAction = createAction(
            description = "Iterate training once",
            iconPath = "menu_icons/Step.png",
        ) {
            with(network) {
                UnsavedChanges.mark()
                launch {
                    trainer.events.beginTraining.fire()
                    trainer.trainOnce(unsupervisedNetwork)
                    trainer.events.endTraining.fire()
                }
            }
        }

        runControls.add(JButton(stepAction))

        // Only add play/stop button for algorithms that benefit from repeated iteration
        // SOM and Competitive networks use iterative learning with decaying parameters
        // Hopfield and RBM typically use single-pass training
        val runsIteratively = unsupervisedNetwork is SOMNetwork || unsupervisedNetwork is CompetitiveNetwork
        if (runsIteratively) {
            val runAction = createAction(
                name = "Run",
                description = "Run training algorithm",
                iconPath = "menu_icons/Play.png",
            ) {
                UnsavedChanges.mark()
                with(network) {
                    trainingJob = launch {
                        trainer.startTraining(unsupervisedNetwork)
                    }
                }
            }
            val stopAction = createAction(
                name = "Stop",
                description = "Stop training algorithm",
                iconPath = "menu_icons/Stop.png",
            ) {
                launch {
                    trainer.stopTraining()
                }
                trainingJob?.cancel()
            }
            runControls.add(ToggleButton(listOf(runAction, stopAction)).apply {
                setAction("Run")
                trainer.events.beginTraining.on(Dispatchers.Swing) {
                    this@dialog.cursor = Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR)
                    setAction("Stop")
                }
                trainer.events.endTraining.on {
                    this@dialog.cursor = Cursor.getPredefinedCursor(Cursor.DEFAULT_CURSOR)
                    setAction("Run")
                }
            })
        }

        val resetAction = createAction(
            name = "Randomize",
            description = "Randomize network and reset iterations",
            iconPath = "menu_icons/Rand.png",
        ) {
            unsupervisedNetwork.randomize(null)
            trainer.iteration = 0
            trainer.events.progressUpdated.fireAsync("Iteration" to trainer.iteration)
        }
        val resetButton = JButton(resetAction)
        resetButton.hideActionText = true
        runControls.add(resetButton)

        val labelPanel = LabelledItemPanel()
        val iterationsLabel = JLabel(trainer.iteration.toString())
        labelPanel.addItem("Iterations:", iterationsLabel)
        labelPanel.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) {
                    trainer.iteration = 0
                    trainer.events.iterationReset.fire()
                    iterationsLabel.text = trainer.iteration.toString()
                }
            }
        })
        runControls.add(labelPanel, "wrap")

        // Fired every training iteration; awaiting the EDT here would pace training by the display
        trainer.events.progressUpdated.onUi(viewScope) {
            iterationsLabel.text = "" + trainer.iteration
        }

        runControls.layout = MigLayout("gap 0px 0px, ins 0")

        // The trainer's only settings limit how long Run continues, so they are moot without a Run button
        if (runsIteratively) {
            val preferencesButton = JButton(createAction(
                name = "Trainer properties",
                description = "Edit trainer preferences",
                iconPath = "menu_icons/Tools.png",
            ) {
                trainer.createEditorDialog().display()
            })
            runControls.add(preferencesButton)
        }

        // Create data frame for unsupervised data with explicit columns like DataSetPanel
        fun createUnsupervisedDataFrame(data: MutableList<MutableList<Double>>): BasicDataFrame {
            val inputSize = unsupervisedNetwork.inputLayer.size
            val columns = (0 until inputSize).map { i ->
                Column("Input ${i + 1}", Column.DataType.DoubleType)
            }.toMutableList()
            
            return BasicDataFrame(
                data.copy().map { it.map { value -> value as Any? }.toMutableList() }.toMutableList(),
                columns
            )
        }

        // Create data panels for training and testing data
        fun createUnsupervisedDataPanel(data: MutableList<MutableList<Double>>) = object : JPanel() {
            val dataFrame = createUnsupervisedDataFrame(data)
            val tablePanel = SimbrainTablePanel(dataFrame, false).apply {
                applyCommonTrainerAttributes(this@dialog)
                toolbar.addSeparator()
                val advanceRowCheckbox = autoAdvanceCheckbox()
                toolbar.add(
                    table.createApplyAction("Apply inputs") {
                        unsupervisedNetwork.inputLayer.setActivations(dataFrame.getRow<Double>(it).toDoubleArray())
                        trainAction(network)
                        if (advanceRowCheckbox.isSelected) {
                            incrementSelectedRow()
                        }
                    }
                )
                toolbar.add(advanceRowCheckbox)
            }
            val addRemoveRows = AddRemoveRows(listOf(tablePanel.table))
            init {
                layout = MigLayout("gap 0px 0px, ins 0")
                add(tablePanel, "wrap")
                add(addRemoveRows)
            }
        }

        val trainingDataPanel = createUnsupervisedDataPanel(unsupervisedNetwork.trainingData)
        val testingDataPanel = createUnsupervisedDataPanel(unsupervisedNetwork.testingData)

        fun syncDataSet() {
            // Extract data from the table panels and update the network's data
            unsupervisedNetwork.trainingData = trainingDataPanel.tablePanel.table.model.get2DDoubleList().toMutableListOfLists()
            unsupervisedNetwork.testingData = testingDataPanel.tablePanel.table.model.get2DDoubleList().toMutableListOfLists()
        }

        val dataSetTabPane = JTabbedPane().apply {
            addTab("Training data", trainingDataPanel)
            addTab("Testing data", testingDataPanel)
        }

        trainer.events.beginTraining.on(Dispatchers.Default) { syncDataSet() }

        mainPanel.add(runControls, "wrap, gapbottom 10px")
        mainPanel.add(dataSetTabPane, "span, grow")

        addCommitTask { syncDataSet() }
        addCloseTask {
            trainingJob?.cancel()
        }

        contentPane = mainPanel
        setAsDoneDialog()
    }
}

context(NetworkPanel)
fun UnsupervisedNetwork.makeTrainerPanel(): StandardDialog = getUnsupervisedTrainingPanel(this) {
    this.trainOnCurrentPattern()
}

fun NetworkPanel.showSRNCreationDialog(): StandardDialog {

    val creator = SRNNetwork.SRNCreator(
        network.placementManager.insertionLocation
    )
    return creator.createEditorDialog {
        addSubnetworkAction(this@NetworkPanel) { creator.create() }
    }

}

fun NetworkPanel.showBPTTCreationDialog(): StandardDialog {

    val creator = BPTTNetwork.BPTTCreator(
        network.placementManager.insertionLocation
    )
    return creator.createEditorDialog {
        addSubnetworkAction(this@NetworkPanel) { creator.create() }
    }

}

fun main() {
    val networkComponent = NetworkComponent("")
    val np = NetworkPanel(networkComponent)
    val result = with(networkComponent.network) {
        val backpropNetwork = BackpropNetwork(intArrayOf(50, 20, 50))
        addNetworkModelAsync(backpropNetwork)
        backpropNetwork
    }
    BackpropNetworkNode(np, result).propertyDialog.display()
}

context(Network)
fun UnsupervisedNetwork.createTrainOnPatternAction() = createAction(
    name = "Train on current pattern...",
    description = "Train network on current pattern for specified number of iterations.",
) {
    val iterations: Int? = showNumericInputDialog("Iterations: ", NetworkPreferences.numberOfIterations)?.toInt()
    if (iterations != null) {
        NetworkPreferences.numberOfIterations = iterations
        runWithProgressWindow(iterations, batchSize = 10) {
            trainOnCurrentPattern()
        }
    }
}

context(NetworkPanel)
fun UnsupervisedNetwork.createTrainOnceOnPatternAction() = createAction(
    name = "Train once on current pattern",
    description = "Train network for one iteration on current pattern.",
    keyboardShortcut = KeyCombination('T')
) {
    with(network) {trainOnCurrentPattern()}
}
