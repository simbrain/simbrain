/**
 * The editor a creation dialog shows for a [LayeredNetworkTemplate]: one row per layer, with its number of neurons and
 * its type. The property editor has no way to show a list of layers, so this stands in for it; making the network
 * and adding it are left to the dialog, as for any other template.
 */
package org.simbrain.network.gui.dialogs

import org.simbrain.network.subnetworks.LayerList
import org.simbrain.network.subnetworks.LayerSpec
import org.simbrain.network.subnetworks.LayerType
import org.simbrain.network.subnetworks.LayeredNetworkTemplate
import org.simbrain.util.MessageKind
import org.simbrain.util.showMessage
import java.awt.Dimension
import java.awt.FlowLayout
import javax.swing.*

/**
 * @param template the template whose layers are shown, and are set by [commit]
 * @param onRowsChanged called when the number of rows has changed, for the window to fit itself to them
 */
class LayeredNetworkCreationPanel(
    private val template: LayeredNetworkTemplate,
    private val onRowsChanged: () -> Unit
) : JPanel() {

    private val mainPanel: Box = Box.createVerticalBox()

    private val layersTF = JTextField()

    /**
     * Panel containing the variable number of layer edit rows.
     */
    private val layerPanel: Box = Box.createVerticalBox()

    /** The rows, from the input layer to the output layer. They are shown the other way up, output on top. */
    private val rows: MutableList<LayerCreationPanel> = ArrayList()

    init {
        val header = Box.createHorizontalBox()
        header.alignmentX = RIGHT_ALIGNMENT
        header.add(JLabel("Number of layers: "))
        layersTF.text = "" + template.layers.layers.size
        layersTF.columns = 3
        val applyButton = JButton("Change")
        applyButton.addActionListener { changeNumberOfLayers() }
        header.add(layersTF)
        header.add(applyButton)
        mainPanel.add(header)
        mainPanel.add(JSeparator(SwingConstants.HORIZONTAL))

        // TODO: ScrollPane

        // Add layer panel
        mainPanel.add(layerPanel)
        showRows(template.layers)
        add(mainPanel)
    }

    private fun changeNumberOfLayers() {
        val numLayers = layersTF.text.trim().toIntOrNull()?.takeIf { it >= LayerList.MIN_LAYERS }
        if (numLayers == null) {
            showMessage(
                "The number of layers must be a whole number, ${LayerList.MIN_LAYERS} or more.", MessageKind.ERROR
            )
            return
        }
        showRows(LayerList.ofSizes(*IntArray(numLayers) { DEFAULT_LAYER_SIZE }))
        onRowsChanged()
    }

    /**
     * Re-initialize the panels, with one layer editor per row.
     */
    private fun showRows(layers: LayerList) {
        layerPanel.removeAll()
        rows.clear()
        val numLayers = layers.layers.size
        layers.layers.forEachIndexed { index, spec ->
            val label = when {
                index == 0 -> "Input layer"
                index == numLayers - 1 -> "Output layer"
                numLayers == 3 -> "Hidden layer"
                else -> "Hidden layer $index"
            }
            rows.add(LayerCreationPanel(label, spec))
        }
        rows.asReversed().forEach {
            layerPanel.add(it)
            layerPanel.add(JSeparator(SwingConstants.HORIZONTAL))
        }
        layerPanel.revalidate()
    }

    /**
     * Set the layers of the template to what the rows show.
     *
     * @throws IllegalArgumentException if a row does not hold a number of neurons, with a message for the user
     */
    fun commit() {
        template.layers = LayerList(rows.map { it.spec })
    }

    /**
     * JPanel which contains information about one layer of a layered network.
     * Displayed as: Custom label | Number of Neurons: [TextField] Neuron Type: [ComboBox]
     */
    class LayerCreationPanel(private val label: String, initial: LayerSpec) : JPanel() {

        private val numNeuronsField = JTextField()

        private val neuronTypeComboBox = JComboBox(LayerType.entries.toTypedArray())

        init {
            numNeuronsField.columns = 2
            numNeuronsField.text = "" + initial.size
            neuronTypeComboBox.selectedItem = initial.type

            // Lay out all components horizontally
            val component = Box.createHorizontalBox()
            component.alignmentX = LEFT_ALIGNMENT
            val firstLabel = JLabel(label)
            firstLabel.preferredSize = Dimension(100, 10)
            component.add(firstLabel)
            component.add(JSeparator(SwingConstants.VERTICAL))
            component.add(Box.createHorizontalStrut(20))
            val numNeuronsLabel = JLabel("Number of neurons:")
            component.add(numNeuronsLabel)
            component.add(numNeuronsField)
            component.add(Box.createHorizontalStrut(15))
            val typeLabel = JLabel("Neuron type:")
            component.add(typeLabel)
            component.add(neuronTypeComboBox)

            // Add the main horizontal box to the JPanel
            this.layout = FlowLayout(FlowLayout.LEFT)
            add(component)
        }

        /** @throws IllegalArgumentException if the row does not hold a number of neurons */
        val spec: LayerSpec
            get() {
                val size = numNeuronsField.text.trim().toIntOrNull()?.takeIf { it > 0 }
                    ?: throw IllegalArgumentException("$label needs a whole number of neurons, 1 or more.")
                return LayerSpec(size, neuronTypeComboBox.selectedItem as LayerType)
            }
    }

    companion object {
        private const val DEFAULT_LAYER_SIZE = 5
    }
}
