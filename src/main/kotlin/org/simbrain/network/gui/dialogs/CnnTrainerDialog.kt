/**
 * The CNN training dialog: the shared run controls over a [CnnTrainer] made for the dialog, above the training and
 * testing tables.
 */
package org.simbrain.network.gui.dialogs

import kotlinx.coroutines.Dispatchers
import net.miginfocom.swing.MigLayout
import org.simbrain.network.gui.NetworkPanel
import org.simbrain.network.subnetworks.ConvolutionalNeuralNetwork
import org.simbrain.network.trainers.CnnTrainer
import org.simbrain.network.trainers.TrainingDataset
import org.simbrain.util.*
import java.awt.Dialog
import javax.swing.*

/**
 * Creates a training dialog for a [ConvolutionalNeuralNetwork], analogous to [getSupervisedTrainingDialog].
 */
context(networkPanel: NetworkPanel)
fun ConvolutionalNeuralNetwork.getCnnTrainingDialog(): StandardDialog {
    val cnnNetwork = this
    val trainer = CnnTrainer(networkPanel.network, cnnNetwork.inputTensorLayer, cnnNetwork.outputArray, cnnNetwork.trainerConfig).apply {
        trainingData = cnnNetwork.trainingSet
        testingData = cnnNetwork.testingSet
    }
    val parentWindow = SwingUtilities.getWindowAncestor(networkPanel)
    return StandardDialog(parentWindow as? JFrame, "Train CNN").apply {

        isModal = true
        isAlwaysOnTop = false
        modalityType = Dialog.ModalityType.APPLICATION_MODAL
        addWindowFocusListener(object : java.awt.event.WindowAdapter() {
            override fun windowGainedFocus(e: java.awt.event.WindowEvent?) {
                toFront()
            }
        })

        val runControls = JPanel()
        runControls.layout = MigLayout("ins 0, gap 0px 8px")
        val trainerControls = trainer.createControls()

        fun createDataSetPanel(dataSet: TrainingDataset) = dataSet.createDataSetPanel(this@apply) { selectedRow ->
            // Apply input to the network and run forward pass
            val input = inputDataFrame.getRow<Double>(selectedRow).toDoubleArray()
            trainer.syncFromNetwork()
            val output = trainer.forwardPass(input)

            // Sync output activations back to the actual network NeuronArrays so GUI updates
            cnnNetwork.outputArray.setActivations(output)
            // Also sync the flatten layer
            val flattenTarget = trainer.flattenConnector.target
            val flatSrc = if (trainer.tensorLayerStages.isNotEmpty()) trainer.tensorLayerStages.last().activations else cnnNetwork.inputTensorLayer.activations
            flattenTarget.setActivations(flatSrc.copyOf())

            // Fire update events so the GUI repaints
            cnnNetwork.inputTensorLayer.events.updated.fire()
            trainer.tensorLayerStages.forEach { it.events.updated.fire() }
            flattenTarget.events.updated.fire()
            cnnNetwork.outputArray.events.updated.fire()

            // Compute and display per-row loss
            val target = targetDataFrame.getRow<Double>(selectedRow).toDoubleArray()
            val loss = trainer.config.lossFunction.loss(output, target)
            showRowError(selectedRow, trainer.config.lossFunction.shortName, loss)
        }

        val trainingDataSetPanel = createDataSetPanel(cnnNetwork.trainingSet)
        val testingDataSetPanel = createDataSetPanel(cnnNetwork.testingSet)

        fun updateOverallValidation() {
            trainerControls.blockedReason = rowCountMismatch(trainingDataSetPanel, testingDataSetPanel)
        }

        trainingDataSetPanel.onRowCountChanged = { _, _ -> updateOverallValidation() }
        testingDataSetPanel.onRowCountChanged = { _, _ -> updateOverallValidation() }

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
            cnnNetwork.trainingSet = trainingDataSetPanel.exportMatrixDataSet()
            cnnNetwork.testingSet = testingDataSetPanel.exportMatrixDataSet()
            trainer.trainingData = cnnNetwork.trainingSet
            trainer.testingData = cnnNetwork.testingSet
        }

        val dataSetTabPane = JTabbedPane().apply {
            addTab("Training data", trainingDataSetPanel)
            addTab("Testing data", testingDataSetPanel)
        }

        trainer.events.beginTraining.on(Dispatchers.Default) { syncDataSet() }
        updateOverallValidation()
        runControls.add(trainerControls, "span, growx, wrap")
        runControls.add(dataSetTabPane, "grow, push, wrap")

        addCommitTask { syncDataSet() }

        contentPane = runControls
        setAsDoneDialog()
    }
}

/** The run controls for a CNN's trainer, which is made for its dialog and ends with it. */
fun CnnTrainer.createControls() = TrainerControls(
    trainer = this,
    settings = {
        with(config) {
            TrainingStatsSettings(
                lossName = lossFunction.shortName,
                testingEnabled = testConfiguration.enabled,
                computeAccuracy = computeAccuracy,
                showStepSize = showEffectiveStepSize,
                stoppingCondition = stoppingCondition
            )
        }
    },
    editProperties = { onCommit -> config.createEditorDialog { onCommit() }.display() },
    markChanged = { UnsavedChanges.mark() },
    initParametersDescription = "Re-initialize CNN filters and dense weights",
    onClose = { job.cancel() }
)
