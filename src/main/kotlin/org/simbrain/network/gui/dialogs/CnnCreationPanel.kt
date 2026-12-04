/**
 * The editor a creation dialog shows for the template of a [ConvolutionalNeuralNetwork]: an input shape, conv and
 * pool layers and dense layers added one by one, and the number of outputs. The property editor has no way to show
 * the lists of layers, so this stands in for it; building the pipeline is the template's work, and adding the
 * network is the dialog's, as for any other template.
 */
package org.simbrain.network.gui.dialogs

import net.miginfocom.swing.MigLayout
import org.simbrain.network.core.*
import org.simbrain.network.subnetworks.CnnPreset
import org.simbrain.network.subnetworks.ConvolutionalNeuralNetwork
import org.simbrain.util.*
import java.awt.BorderLayout
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * @param template the template whose settings are shown, and are set by [commit]
 */
class CnnCreationPanel(private val template: ConvolutionalNeuralNetwork.CreationTemplate) : JPanel(BorderLayout()) {

    // Layer spec models

    private sealed class LayerSpec {
        abstract val template: AttachedModelTemplate<TensorLayer>

        /** Short description of the layer parameters (no output shape). */
        abstract fun description(): String
        abstract fun outputShape(inputShape: TensorShape): TensorShape

        class Conv(override val template: ConvLayerTemplate = ConvLayerTemplate()) : LayerSpec() {
            override fun description(): String =
                "Conv: ${template.kernelSize}x${template.kernelSize}, " +
                        "${template.numFilters} filters, ${template.activation.toDisplayText()}"

            override fun outputShape(inputShape: TensorShape): TensorShape =
                inputShape.convOutputShape(template.kernelSize, template.stride, template.padding, template.numFilters)
        }

        class Pool(override val template: PoolLayerTemplate = PoolLayerTemplate()) : LayerSpec() {
            override fun description(): String =
                "Pool: ${template.poolSize}x${template.poolSize} ${template.poolingType.toDisplayText()}, stride ${template.stride}"

            override fun outputShape(inputShape: TensorShape): TensorShape =
                inputShape.poolOutputShape(template.poolSize, template.stride)
        }
    }

    /** @param neurons the text in the field of the layer, which may not be a number once the user has edited it */
    private data class DenseLayerSpec(var neurons: String = "128")

    private val tensorLayers = mutableListOf<LayerSpec>()
    private val denseLayers = mutableListOf<DenseLayerSpec>()

    // Input shape fields
    private val heightField = JTextField(template.height.toString(), 4)
    private val widthField = JTextField(template.width.toString(), 4)
    private val channelsField = JTextField(template.channels.toString(), 3)

    // Output field
    private val outputNeuronsField = JTextField(template.outputs.toString(), 4)

    private val presetBox = JComboBox(CnnPreset.entries.toTypedArray()).apply { selectedItem = template.preset }

    // Layer list displays
    // Columns: index | description | -> | C | x | H | x | W | Edit | up | down | Remove
    private val tensorLayerListPanel = JPanel(MigLayout(
        "fillx, ins 0, gapy 4",
        "[][grow,fill][][right][][right][][right][][][][]"
    ))
    private val denseLayerListPanel = JPanel(MigLayout(
        "fillx, ins 0, gapy 4",
        "[][grow,fill][][][]"
    ))
    private val flattenLabel = JLabel()

    init {
        val mainPanel = JPanel(MigLayout("fillx, ins 10, wrap", "[grow,fill]"))

        val presetPanel = JPanel(MigLayout("ins 0", "[][]"))
        presetPanel.add(JLabel("Preset:"))
        presetPanel.add(presetBox)
        mainPanel.add(presetPanel)
        presetBox.toolTipText = "A ready-made arrangement of layers. Choosing one replaces the layers below."
        // The box reports a choice even when it is the preset already shown, which must not undo the user's edits
        var shownPreset = template.preset
        presetBox.addActionListener {
            val preset = presetBox.selectedItem as CnnPreset
            if (preset != shownPreset) {
                shownPreset = preset
                showLayers(preset.tensorLayers(), preset.denseLayers)
            }
        }

        // Input shape section
        val inputPanel = JPanel(MigLayout("ins 0", "[][][][][][]"))
        inputPanel.add(JLabel("Input shape:"))
        inputPanel.add(JLabel("C:"))
        inputPanel.add(channelsField)
        inputPanel.add(JLabel("H:"))
        inputPanel.add(heightField)
        inputPanel.add(JLabel("W:"))
        inputPanel.add(widthField)
        mainPanel.add(inputPanel)

        // Auto-update on input shape changes
        val shapeChangeListener = object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) = rebuildAll()
            override fun removeUpdate(e: DocumentEvent?) = rebuildAll()
            override fun changedUpdate(e: DocumentEvent?) = rebuildAll()
        }
        heightField.document.addDocumentListener(shapeChangeListener)
        widthField.document.addDocumentListener(shapeChangeListener)
        channelsField.document.addDocumentListener(shapeChangeListener)

        // Tensor layers section
        val tensorSection = JPanel(MigLayout("fillx, ins 8 12 8 12, wrap", "[grow,fill]")).apply {
            border = Theme.sectionBorder("Tensor layers (conv / pool)")
        }
        val tensorScrollPane = JScrollPane(tensorLayerListPanel).apply {
            border = null
            minimumSize = java.awt.Dimension(0, 130)
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
        }
        tensorSection.add(tensorScrollPane, "growx")

        val tensorButtonPanel = JPanel(MigLayout("ins 4")).apply {
            add(JButton("+ Add conv layer").apply {
                addActionListener { addTensorLayer(LayerSpec.Conv()) }
            })
            add(JButton("+ Add pool layer").apply {
                addActionListener { addTensorLayer(LayerSpec.Pool()) }
            })
        }
        tensorSection.add(tensorButtonPanel)
        mainPanel.add(tensorSection)

        // Flatten label
        mainPanel.add(flattenLabel, "gaptop 5, gapbottom 5")

        // Dense layers section
        val denseSection = JPanel(MigLayout("fillx, ins 8 12 8 12, wrap", "[grow,fill]")).apply {
            border = Theme.sectionBorder("Dense layers")
        }
        val denseScrollPane = JScrollPane(denseLayerListPanel).apply {
            border = null
            minimumSize = java.awt.Dimension(0, 80)
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
        }
        denseSection.add(denseScrollPane, "growx")

        val denseButtonPanel = JPanel(MigLayout("ins 4")).apply {
            add(JButton("+ Add dense layer").apply {
                addActionListener { addDenseLayer(DenseLayerSpec()) }
            })
        }
        denseSection.add(denseButtonPanel)
        mainPanel.add(denseSection)

        // Output section
        val outputPanel = JPanel(MigLayout("ins 0", "[][]"))
        outputPanel.add(JLabel("Output neurons:"))
        outputPanel.add(outputNeuronsField)
        mainPanel.add(outputPanel)

        add(mainPanel)

        showLayers(template.tensorLayers, template.denseLayers)
    }

    /** Replace the layers shown with those given. */
    private fun showLayers(tensor: List<AttachedModelTemplate<TensorLayer>>, dense: List<Int>) {
        tensorLayers.clear()
        tensor.mapTo(tensorLayers) {
            when (it) {
                is ConvLayerTemplate -> LayerSpec.Conv(it)
                is PoolLayerTemplate -> LayerSpec.Pool(it)
                else -> throw IllegalArgumentException("Not a conv or pool layer: ${it.name}")
            }
        }
        denseLayers.clear()
        dense.mapTo(denseLayers) { DenseLayerSpec(it.toString()) }
        rebuildAll()
    }

    private fun getInputShape(): TensorShape? {
        return try {
            TensorShape(
                heightField.text.trim().toInt(),
                widthField.text.trim().toInt(),
                channelsField.text.trim().toInt()
            )
        } catch (e: Exception) {
            null
        }
    }

    // Tensor layer management

    private fun addTensorLayer(spec: LayerSpec) {
        tensorLayers.add(spec)
        rebuildAll()
    }

    private fun removeTensorLayer(index: Int) {
        tensorLayers.removeAt(index)
        rebuildAll()
    }

    private fun editTensorLayer(index: Int) {
        when (val spec = tensorLayers[index]) {
            is LayerSpec.Conv -> spec.template.createEditorDialog(parent = SwingUtilities.getWindowAncestor(this)) {
                rebuildAll()
            }.display()
            is LayerSpec.Pool -> spec.template.createEditorDialog(parent = SwingUtilities.getWindowAncestor(this)) {
                rebuildAll()
            }.display()
        }
    }

    private fun moveTensorLayerUp(index: Int) {
        if (index > 0) {
            val temp = tensorLayers[index]
            tensorLayers[index] = tensorLayers[index - 1]
            tensorLayers[index - 1] = temp
            rebuildAll()
        }
    }

    private fun moveTensorLayerDown(index: Int) {
        if (index < tensorLayers.size - 1) {
            val temp = tensorLayers[index]
            tensorLayers[index] = tensorLayers[index + 1]
            tensorLayers[index + 1] = temp
            rebuildAll()
        }
    }

    // Dense layer management

    private fun addDenseLayer(spec: DenseLayerSpec) {
        denseLayers.add(spec)
        rebuildAll()
    }

    private fun removeDenseLayer(index: Int) {
        denseLayers.removeAt(index)
        rebuildAll()
    }

    private fun moveDenseLayerUp(index: Int) {
        if (index > 0) {
            val temp = denseLayers[index]
            denseLayers[index] = denseLayers[index - 1]
            denseLayers[index - 1] = temp
            rebuildAll()
        }
    }

    private fun moveDenseLayerDown(index: Int) {
        if (index < denseLayers.size - 1) {
            val temp = denseLayers[index]
            denseLayers[index] = denseLayers[index + 1]
            denseLayers[index + 1] = temp
            rebuildAll()
        }
    }

    private fun rebuildAll() {
        rebuildTensorLayerList()
        rebuildDenseLayerList()
    }

    private fun rebuildTensorLayerList() {
        tensorLayerListPanel.removeAll()

        val inputShape = getInputShape()
        var currentShape = inputShape
        var hasError = false

        for ((i, spec) in tensorLayers.withIndex()) {
            // Index column
            tensorLayerListPanel.add(JLabel("${i + 1}."), "right")

            if (currentShape != null && !hasError) {
                try {
                    val out = spec.outputShape(currentShape)
                    // Description
                    tensorLayerListPanel.add(JLabel(spec.description()))
                    // Arrow
                    tensorLayerListPanel.add(JLabel("\u2192"))
                    // C x H x W in separate right-aligned columns
                    tensorLayerListPanel.add(JLabel("${out.channels}"), "right")
                    tensorLayerListPanel.add(JLabel("\u00d7"))
                    tensorLayerListPanel.add(JLabel("${out.height}"), "right")
                    tensorLayerListPanel.add(JLabel("\u00d7"))
                    tensorLayerListPanel.add(JLabel("${out.width}"), "right")
                    currentShape = out
                } catch (e: Exception) {
                    tensorLayerListPanel.add(
                        JLabel("<html><font color='red'>Invalid: ${e.message}</font></html>"),
                        "span 7"
                    )
                    hasError = true
                }
            } else {
                tensorLayerListPanel.add(
                    JLabel("<html><font color='gray'>Cannot compute (earlier error)</font></html>"),
                    "span 7"
                )
            }

            // Buttons
            tensorLayerListPanel.add(JButton("Edit").apply { addActionListener { editTensorLayer(i) } })
            tensorLayerListPanel.add(JButton("\u2191").apply {
                toolTipText = "Move up"
                addActionListener { moveTensorLayerUp(i) }
                isEnabled = i > 0
            })
            tensorLayerListPanel.add(JButton("\u2193").apply {
                toolTipText = "Move down"
                addActionListener { moveTensorLayerDown(i) }
                isEnabled = i < tensorLayers.size - 1
            })
            tensorLayerListPanel.add(JButton("Remove").apply {
                addActionListener { removeTensorLayer(i) }
            }, "wrap")
        }

        // Update flatten label
        if (currentShape != null && !hasError) {
            flattenLabel.text = "Flatten: ${currentShape.size} features"
        } else if (tensorLayers.isEmpty()) {
            flattenLabel.text = "Flatten: (add tensor layers first)"
        } else {
            flattenLabel.text = "Flatten: (fix errors above)"
        }

        tensorLayerListPanel.revalidate()
        tensorLayerListPanel.repaint()
    }

    private fun rebuildDenseLayerList() {
        denseLayerListPanel.removeAll()

        for ((i, spec) in denseLayers.withIndex()) {
            // Index
            denseLayerListPanel.add(JLabel("${i + 1}."), "right")

            // Neurons field
            val neuronsField = JTextField(spec.neurons, 5)
            neuronsField.document.addDocumentListener(object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent?) = updateSpec()
                override fun removeUpdate(e: DocumentEvent?) = updateSpec()
                override fun changedUpdate(e: DocumentEvent?) = updateSpec()
                private fun updateSpec() {
                    spec.neurons = neuronsField.text
                }
            })
            val fieldPanel = JPanel(MigLayout("ins 0", "[][]")).apply {
                add(JLabel("Neurons:"))
                add(neuronsField)
            }
            denseLayerListPanel.add(fieldPanel)

            // Buttons
            denseLayerListPanel.add(JButton("\u2191").apply {
                toolTipText = "Move up"
                addActionListener { moveDenseLayerUp(i) }
                isEnabled = i > 0
            })
            denseLayerListPanel.add(JButton("\u2193").apply {
                toolTipText = "Move down"
                addActionListener { moveDenseLayerDown(i) }
                isEnabled = i < denseLayers.size - 1
            })
            denseLayerListPanel.add(JButton("Remove").apply {
                addActionListener { removeDenseLayer(i) }
            }, "wrap")
        }

        denseLayerListPanel.revalidate()
        denseLayerListPanel.repaint()
    }

    /**
     * Set on the template what the panel shows.
     *
     * @throws IllegalArgumentException if a field does not hold a number, with a message for the user
     */
    fun commit() {
        val inputShape = getInputShape() ?: throw IllegalArgumentException("Invalid input shape.")
        val outputNeurons = outputNeuronsField.text.trim().toIntOrNull()
            ?: throw IllegalArgumentException("Invalid output neuron count.")
        val denseSizes = denseLayers.mapIndexed { index, spec ->
            spec.neurons.trim().toIntOrNull()
                ?: throw IllegalArgumentException("Dense layer ${index + 1} needs a whole number of neurons.")
        }
        // First, since choosing a preset replaces the layers
        template.preset = presetBox.selectedItem as CnnPreset
        template.height = inputShape.height
        template.width = inputShape.width
        template.channels = inputShape.channels
        template.outputs = outputNeurons
        template.tensorLayers = tensorLayers.map { it.template }
        template.denseLayers = denseSizes
    }
}
