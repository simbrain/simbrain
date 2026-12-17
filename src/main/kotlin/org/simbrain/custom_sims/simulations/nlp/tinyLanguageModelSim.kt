/**
 * The Tiny Language Model simulation: builds a [TinyLanguageModel] from a training text, couples its
 * context window to a text world, and adds the control panel (train, reset, sampling) and sidebar.
 */
package org.simbrain.custom_sims.simulations.nlp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import net.miginfocom.swing.MigLayout
import org.json.JSONObject
import org.simbrain.custom_sims.*
import org.simbrain.network.NetworkComponent
import org.simbrain.network.gui.nodes.createTrainingDialog
import org.simbrain.network.llm.TinyLanguageModel
import org.simbrain.network.llm.TinyLmConfig
import org.simbrain.network.trainers.SamplingStrategy
import org.simbrain.util.*
import org.simbrain.util.propertyeditor.AnnotatedPropertyEditor
import org.simbrain.util.propertyeditor.EditableObject
import org.simbrain.util.propertyeditor.GuiEditable
import org.simbrain.util.propertyeditor.objectWrapper
import org.simbrain.util.widgets.SimbrainTextPane
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.gui.SimbrainDesktop
import org.simbrain.world.textworld.EmbeddingType
import org.simbrain.world.textworld.TextWorldComponent
import org.simbrain.world.textworld.TextWorldStatus
import org.simbrain.world.textworld.TokenEmbeddingBuilder
import java.awt.Dimension
import java.io.File
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane

class TinyLmSimOptions(var showTransformerOptions: Boolean = true) : EditableObject {

    var contextSize by GuiEditable(
        initValue = 24,
        description = "Number of tokens in a context window",
        order = 10,
    )

    var embeddingDimension by GuiEditable(
        description = "Width of the residual stream. Must be divisible by the number of attention heads.",
        initValue = 20,
        order = 20,
        conditionallyVisibleBy = TinyLmSimOptions::showTransformerOptions,
    )

    var numHeads by GuiEditable(
        label = "Attention heads",
        description = "Number of attention heads. Must divide the embedding dimension.",
        initValue = 4,
        order = 22,
        conditionallyVisibleBy = TinyLmSimOptions::showTransformerOptions,
    )

    var numLayers by GuiEditable(
        label = "Layers",
        description = "Number of transformer layers",
        initValue = 1,
        order = 24,
        conditionallyVisibleBy = TinyLmSimOptions::showTransformerOptions,
    )

    var hiddenSize by GuiEditable(
        initValue = 30,
        description = "Number of hidden units in each transformer layer's MLP",
        order = 25,
    )

    var trainerTextPath by GuiEditable(
        label = "Training text path",
        initValue = simulationsPath / "texts" / "casual_texting_small.txt",
        description = "Text used to train the model",
        order = 30,
        useFileChooser = true,
    )

    var testTextPath by GuiEditable(
        label = "Testing text path",
        initValue = "",
        description = "Optional separate text file for testing. If empty, training text will be split automatically.",
        order = 35,
        useFileChooser = true,
    )

    var trainTestSplit by GuiEditable(
        initValue = 0.6,
        description = "Fraction of data to use for training (0.0-1.0). Only used if no separate test file is provided.",
        order = 36,
    )

    var tokenizer by GuiEditable(
        initValue = SimpleTokenizer(usePunctuation = true) as Tokenizer<*>,
        description = "Options for tokenizing the text",
        tab = "Text parsing",
        order = 20,
    )
}

/**
 * To run from command line, use:
 * `gradle runSim -PsimName="Tiny language model" -PoptionString='{"contextSize": 12, "embeddingDimension": 16, "textFile": "chess.txt", "trainingIterations": 100, "enableConsoleOutput": true}'`
 *
 * Available options:
 * - contextSize: Number of tokens in context window (default: 24)
 * - embeddingDimension: Residual stream width (default: 20)
 * - numHeads: Attention heads; must divide embeddingDimension (default: 4)
 * - numLayers: Transformer layers (default: 1)
 * - hiddenSize: MLP hidden units (default: 30)
 * - textFile: Training text filename in simulations/texts/ (default: "casual_texting_small.txt")
 * - testFile: Optional test text filename in simulations/texts/ (default: none, auto-split training data)
 * - trainTestSplit: Fraction for training when auto-splitting (default: 0.6)
 * - usePunctuation: Whether tokenizer should include punctuation (default: true)
 * - trainingIterations: Number of training iterations to run (default: 0, no training)
 * - workspaceIterations: Number of workspace iterations to run (default: 0)
 * - enableConsoleOutput: Print debug info to console (default: false)
 * - learningRate: Learning rate for the Adam optimizer (default: 0.001)
 * - samplingStrategy: how to sample from the distribution to produce new tokens
 */
val tinyLanguageModelSim = newSim("tiny_language_model") { optionString ->

    // Training and debugging parameters
    var trainingIterations = 0
    var workspaceIterations = 0
    var enableConsoleOutput = false
    var learningRate = 0.001
    var samplingStrategy: SamplingStrategy = SamplingStrategy.TopP()

    val options = if (optionString?.isNotEmpty() == true) {
        // Parse parameters from gradle
        val jsonOptions = JSONObject(optionString)
        trainingIterations = jsonOptions.optInt("trainingIterations", 0)
        workspaceIterations = jsonOptions.optInt("workspaceIterations", 0)
        enableConsoleOutput = jsonOptions.optBoolean("enableConsoleOutput", false)
        learningRate = jsonOptions.optDouble("learningRate", 0.001)

        val samplingStrategyStr = jsonOptions.optString("samplingStrategy", "topp")
        samplingStrategy = when (samplingStrategyStr.lowercase()) {
            "greedy" -> SamplingStrategy.Greedy
            "topk" -> SamplingStrategy.TopK(
                k = jsonOptions.optInt("topK", 5),
            )
            "topp" -> SamplingStrategy.TopP(
                p = jsonOptions.optDouble("topP", 0.9),
            )
            else -> SamplingStrategy.TopK(k = 5)
        }

        TinyLmSimOptions().apply {
            contextSize = jsonOptions.optInt("contextSize", contextSize)
            embeddingDimension = jsonOptions.optInt("embeddingDimension", embeddingDimension)
            numHeads = jsonOptions.optInt("numHeads", numHeads)
            numLayers = jsonOptions.optInt("numLayers", numLayers)
            hiddenSize = jsonOptions.optInt("hiddenSize", hiddenSize)
            if (jsonOptions.has("textFile")) {
                trainerTextPath = simulationsPath / "texts" / jsonOptions.getString("textFile")
            }
            if (jsonOptions.has("testFile")) {
                testTextPath = simulationsPath / "texts" / jsonOptions.getString("testFile")
            }
            trainTestSplit = jsonOptions.optDouble("trainTestSplit", trainTestSplit)
            if (jsonOptions.has("usePunctuation")) {
                tokenizer = SimpleTokenizer(usePunctuation = jsonOptions.getBoolean("usePunctuation")) as Tokenizer<*>
            }
        }
    } else {
        // Use GUI dialog for interactive mode
        TinyLmSimOptions().showAPEOptionDialog("Tiny language model") ?: return@newSim
    }

    workspace.clearWorkspace()
    // Token generation shouldn't wait for each step to be drawn; the views sample it at their own frame rate
    workspace.runAsFastAsPossible = true

    val contextSize = options.contextSize
    // The embedding dimension must split evenly across heads
    val embeddingDimension = options.embeddingDimension.let {
        it + (options.numHeads - it % options.numHeads) % options.numHeads
    }

    // Load training and test data
    val trainingText = File(options.trainerTextPath).readText()

    val (trainingTextFinal, testTextFinal) = if (options.testTextPath.isNotEmpty() && File(options.testTextPath).exists()) {
        // Use separate test file
        val testText = File(options.testTextPath).readText()
        trainingText to testText
    } else {
        // Can't use splitDataSet in trainingutils (which shuffles rows before splitting) because order matters, so we need a sequential split
        val allTokens = trainingText.tokenize(options.tokenizer).map { it.token }
        val splitIndex = (allTokens.size * options.trainTestSplit).toInt()

        val trainTokens = allTokens.take(splitIndex)
        val testTokens = allTokens.drop(splitIndex)

        val trainText = trainTokens.tokensToString(options.tokenizer)
        val testText = testTokens.tokensToString(options.tokenizer)
        trainText to testText
    }

    // Build token embedding from combined vocabulary (training + test)
    val combinedText = "$trainingTextFinal $testTextFinal"
    val tokenEmbedding = TokenEmbeddingBuilder().apply {
        embeddingType = EmbeddingType.OneHot()
        tokenizer = options.tokenizer
    }.build(combinedText)

    val tokenizer by tokenEmbedding::tokenizer

    // Network
    val networkComponent = addNetworkComponent("Network")
    val network = networkComponent.network

    // Vocabulary index of a token, resolved through the embedding (-1 for unknown tokens,
    // which the model embeds as zero rows)
    fun tokenId(token: String): Int = tokenEmbedding.get(token).indexOfFirst { it != 0.0 }

    fun tokenIds(text: String): IntArray =
        text.tokenize(tokenizer).map { tokenId(it.token) }.toIntArray()

    val languageModel = TinyLanguageModel(TinyLmConfig(
        contextSize = contextSize,
        embedDim = embeddingDimension,
        numHeads = options.numHeads,
        hiddenDim = options.hiddenSize,
        vocabSize = tokenEmbedding.size,
        numLayers = options.numLayers,
    )).apply {
        label = "Transformer"
        tokenLabels = ArrayList(tokenEmbedding.tokens)
        this.learningRate = learningRate
    }
    languageModel.setCorpus(
        tokenIds(trainingTextFinal),
        testTextFinal.takeIf { it.isNotEmpty() }?.let(::tokenIds),
    )
    if (languageModel.trainer.testingWindows.isEmpty() && testTextFinal.isNotEmpty()) {
        withGui {
            showMessage(
                "If test data is desired, at least ${contextSize + 1} tokens are required for the test set. " +
                    "To achieve this, consider lowering the train/test split ratio or using a larger dataset.",
                MessageKind.WARNING,
                heading = "Test set is empty because there is insufficient test data"
            )
        }
    }

    languageModel.tokenizer = tokenizer
    languageModel.samplingStrategy = samplingStrategy

    with(network) {
        addNetworkModels(languageModel)
    }

    // Text World showing the model's sliding context window, editable while stopped
    val textWorldComponent = addTextWorld("Text inputs")
    textWorldComponent.world.tokenEmbedding = tokenEmbedding
    textWorldComponent.world.highlightCurrentToken = false
    textWorldComponent.world.autoAdvance = false

    setupGeneration(workspace)
    setupTinyLmGui(workspace)

    withGui {
        val textWorldDesktopComponent = SimbrainDesktop.getDesktopComponent(textWorldComponent)
        SimbrainDesktop.onboardingManager.showPopup(
            PopupConfig(
                title = "Language model prompt",
                message = "To enter a prompt, add some text here. Then click Play (or Step) on the main toolbar — " +
                    "each workspace step generates one token. Pause the workspace to edit the text; " +
                    "it continues from your edit on the next Play.",
                targetComponent = textWorldDesktopComponent as javax.swing.JComponent,
                placement = PopupPlacement.BOTTOM_CENTER,
                suppressionKey = "tiny_language_model_prompt_help",
                style = PopupStyle.SUCCESS
            )
        )
    }

    languageModel.location = point(0, 0)

    // Run training and workspace iterations if specified (for headless mode)
    if (trainingIterations > 0 || workspaceIterations > 0) {

        if (enableConsoleOutput) {
            println("Starting headless execution...")
            println("Training iterations: $trainingIterations")
            println("Workspace iterations: $workspaceIterations")
            println("Learning rate: $learningRate")
            println("Context size: $contextSize")
            println("Embedding dimension: $embeddingDimension")
            println("Heads: ${options.numHeads}, layers: ${options.numLayers}")
            println("Training windows: ${languageModel.trainer.trainingWindows.size}")
            println("Test windows: ${languageModel.trainer.testingWindows.size}")
            println()
        }

        try {
            if (trainingIterations > 0) {
                if (enableConsoleOutput) println("Starting training...")
                runBlocking {
                    repeat(trainingIterations) { iteration ->
                        languageModel.trainer.trainOnce()
                        if (enableConsoleOutput) {
                            val accuracy = languageModel.trainer.lastTrainingAccuracy
                                ?.let { ", Accuracy: ${"%.1f".format(it * 100)}%" } ?: ""
                            println("Iteration ${iteration + 1}/$trainingIterations, " +
                                "Train Loss: ${"%.6f".format(languageModel.trainer.lastTrainingError)}$accuracy")
                        }
                    }
                }
                if (enableConsoleOutput) println("Training completed.")
            }

            if (workspaceIterations > 0) {
                if (enableConsoleOutput) println("Starting workspace iterations...")
                repeat(workspaceIterations) { iteration ->
                    workspace.iterateSuspend()
                    if (enableConsoleOutput && (iteration + 1) % 10 == 0) {
                        println("Workspace iteration ${iteration + 1}/$workspaceIterations")
                    }
                }
                if (enableConsoleOutput) println("Workspace iterations completed.")
            }
        } catch (e: Exception) {
            println("ERROR during execution: ${e.message}")
            e.printStackTrace()
            throw e
        }

        if (enableConsoleOutput) {
            println("Headless execution completed successfully!")
            println("Final training loss: ${"%.6f".format(languageModel.trainer.lastTrainingError)}")
        }
    }

}.registerReopenFunction { workspace ->
    setupGeneration(workspace)
    setupTinyLmGui(workspace)
}

/**
 * Wires the model's context window to the text world as a two-way document sync — the
 * sliding window streams into the text world while the model writes, and text typed there
 * while the workspace is paused replaces the model's context. Typing a prompt and
 * pressing Play is all it takes: there is no run mode, and a model with no context
 * idles waiting for input. The model samples and feeds back its own tokens, so the old
 * hand-ordered update actions are gone — the default workspace update (couplings, then
 * components) drives everything. Recreating existing couplings on reopen is safe: the
 * coupling manager stores them in a set.
 */
fun SimulationScope.setupGeneration(workspace: Workspace) {

    val network = workspace.componentList.filterIsInstance<NetworkComponent>().first().network
    val languageModel = network.getModels<TinyLanguageModel>().first()
    val textWorld = workspace.componentList.filterIsInstance<TextWorldComponent>().first().world

    textWorld.highlightCurrentToken = false
    textWorld.autoAdvance = false
    val vocabulary = (languageModel.tokenLabels ?: arrayListOf()).map(String::lowercase).toSet()
    textWorld.statusMessageProvider = {
        val typedTokens = textWorld.text.tokenize(languageModel.tokenizer).map { it.token }
        val unrecognized = typedTokens.filter { it.lowercase() !in vocabulary }.distinct()
        // While running the document is read-only, so an unusable prompt can only be fixed by pausing.
        val running = workspace.updater.isRunning
        when {
            typedTokens.isEmpty() -> TextWorldStatus(
                if (running) "No prompt — pause, then type a vocabulary token"
                else "No prompt — type a vocabulary token to begin",
                warning = true,
            )
            unrecognized.size == typedTokens.size -> TextWorldStatus(
                if (running) "No known tokens — pause, then see Show vocabulary"
                else "No known tokens — see Show vocabulary",
                warning = true,
            )
            unrecognized.isNotEmpty() -> TextWorldStatus(
                "Ignored token${if (unrecognized.size == 1) "" else "s"} not in the vocabulary: " +
                    unrecognized.take(3).joinToString(", ") +
                    if (unrecognized.size > 3) ", …" else ""
            )
            else -> null
        }
    }

    with(workspace.couplingManager) {
        createCoupling(
            textWorld.getProducer("getText"),
            languageModel.getConsumer("setContextWindow"),
        )
        createCoupling(
            languageModel.getProducer("getContextWindow"),
            textWorld.getConsumer("setTextIfChanged"),
        )
    }
}

/** The sim's desktop chrome — control panel, window placement, sidebar — rebuilt on reopen too. */
private suspend fun SimulationScope.setupTinyLmGui(workspace: Workspace) {
    val networkComponent = workspace.componentList.filterIsInstance<NetworkComponent>().first()
    val languageModel = networkComponent.network.getModels<TinyLanguageModel>().first()
    val textWorldComponent = workspace.componentList.filterIsInstance<TextWorldComponent>().first()

    fun readOnlyText(content: String, width: Int = 440) = JScrollPane(
        SimbrainTextPane().apply {
            text = content
            isEditable = false
            caretPosition = 0
        },
        JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
        JScrollPane.HORIZONTAL_SCROLLBAR_NEVER,
    ).apply {
        preferredSize = Dimension(width, 420)
    }

    /** Builds [content] and shows it on the event thread, since the buttons that call this run off it. */
    fun showDialog(dialogTitle: String, content: () -> JComponent) {
        swingInvokeLater {
            StandardDialog().apply {
                title = dialogTitle
                contentPane = content()
                isModal = false
                setAsDoneDialog()
                makeVisible()
            }
        }
    }

    fun showTextDialog(dialogTitle: String, content: String) = showDialog(dialogTitle) { readOnlyText(content) }

    val trainingIds = languageModel.corpusTokenIds
    val testingIds = languageModel.testCorpusTokenIds?.takeIf { it.isNotEmpty() }

    /** One text of the corpus under a heading that says how much of it there is. */
    fun corpusColumn(heading: String, ids: IntArray, windows: Int) =
        JPanel(MigLayout("ins 0, fill, wrap 1", "[grow, fill]", "[][][grow, fill]")).apply {
            add(Theme.sectionLabel(heading))
            add(JLabel(
                if (windows > 0) "${ids.size} tokens, $windows windows"
                else "${ids.size} tokens, too few to fill a context window, so not used"
            ))
            add(readOnlyText(languageModel.decode(ids), width = 380))
        }

    fun showCorpusDialog() {
        when {
            trainingIds == null -> showTextDialog("Training text", "No training corpus")
            testingIds == null -> showTextDialog("Training text", languageModel.decode(trainingIds))
            else -> showDialog("Training and testing text") {
                JPanel(MigLayout("ins 12, fill, gap 16", "[grow, fill, sg][grow, fill, sg]", "[grow, fill]")).apply {
                    add(corpusColumn("Training text", trainingIds, languageModel.trainer.trainingWindows.size))
                    add(corpusColumn("Testing text", testingIds, languageModel.trainer.testingWindows.size))
                }
            }
        }
    }

    withGui {
        val textWorldWidth = 401
        val textWorldHeight = 372
        val controlPanel = createControlPanel("Language model controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP + textWorldHeight + SIM_WINDOW_GAP) {

            addButton("Train...", Dispatchers.Swing) {
                languageModel.createTrainingDialog(SimbrainDesktop.frame).display()
            }.apply {
                toolTipText = "Open the trainer: run, stop, or step training and watch the loss curve."
            }

            addButton("Reset weights") {
                languageModel.resetWeights()
            }.apply {
                toolTipText = "Replace the trained weights with new random ones and start training over."
            }

            addButton("Clear context") {
                textWorldComponent.world.text = ""
                languageModel.clearWindow()
            }.apply {
                toolTipText = "Clear the document, the context window, and the diagram's activations; " +
                    "trained weights are kept."
            }

            addSeparator()

            addButton("Show vocabulary") {
                val labels = languageModel.tokenLabels ?: arrayListOf()
                showTextDialog("Vocabulary (${labels.size} tokens)", labels.joinToString("\n"))
            }.apply {
                toolTipText = "Open a list of every token the model knows."
            }

            addButton(if (testingIds == null) "Show training text" else "Show train/test text") {
                showCorpusDialog()
            }.apply {
                toolTipText = if (testingIds == null) "Open the full text the model is trained on."
                else "Open the text the model is trained on beside the text held back to test it."
            }

            addSeparator()

            addSliderWithTextField(
                "Temperature", 0.01, 2.0, languageModel.samplingTemperature, 0.01, showValueField = true,
                toolTip = "Higher values make generated text more random; lower values make it more predictable."
            ) { temp ->
                languageModel.samplingTemperature = temp
            }

            addButton("Configure sampling strategy...") {
                val wrapper = objectWrapper("Sampling strategy", languageModel.samplingStrategy.copy() as SamplingStrategy)
                val editor = AnnotatedPropertyEditor(wrapper)
                val dialog = StandardDialog(editor).apply {
                    title = "Configure sampling strategy"
                    addCommitTask {
                        editor.commitChanges()
                        languageModel.samplingStrategy = wrapper.editingObject as SamplingStrategy
                    }
                }
                dialog.display()
            }.apply {
                toolTipText = "Choose how the next token is picked from the model's predictions: greedy, top-k, or top-p sampling."
            }

        }.awaitLayout()
        controlPanel.setLocation(
            controlPanel.centeredXInColumn(SIM_WINDOW_GAP, textWorldWidth),
            SIM_WINDOW_GAP + textWorldHeight + SIM_WINDOW_GAP
        )
        place(textWorldComponent, SIM_WINDOW_GAP, SIM_WINDOW_GAP, textWorldWidth, textWorldHeight)
        place(networkComponent, SIM_WINDOW_GAP + textWorldWidth + SIM_WINDOW_GAP, SIM_WINDOW_GAP, 900, 700)
    }

    addSidebarInfo(TINY_LM_SIDEBAR)
}

private val TINY_LM_SIDEBAR = """
        # Tiny Language Model

        A small GPT-style language model built from explicit tensor operations. This simulation demonstrates how a transformer processes text and how training changes its internals. Every intermediate value in the computation is visible: the residual stream, the attention heads, the weight matrices, and the gradients that flow backward during training.

        For a detailed walk-through on LLMs and transformer models that complements this discussion see the chapter on transformers [here](https://downloads.jeffyoshimi.net/NeuralNetworksCogsci.pdf).

        # Simulation Details

        ## Control Panel Settings

        - `Train...` opens the trainer (see [Train the model](#activity-1-train-the-model)).
        - `Reset weights` replaces the trained weights with new random ones and starts training over.
        - `Clear context` clears the text, the model's context window, and the activations shown in the diagram. Trained weights are kept.
        - `Show vocabulary` displays the tokens the model recognizes.
        - `Show train/test text` displays the text the model is trained on beside the text held back to test it. With no testing text it reads `Show training text`.
        - `Temperature` controls how varied the generated tokens are.
        - `Configure sampling strategy...` changes how the next token is selected.

        ## Reading the Diagram

        The model's interior is a live diagram of its computation. Data flows bottom to top.

        ## The residual stream is the spine

        The column of wide tiles running up the diagram is the residual stream: the model's working memory. Each tile is a real matrix with one row per context position and one column per embedding dimension. At the bottom, token embeddings plus learned position vectors write the initial state (`residual in`). Each layer then reads the stream, computes a correction, and adds it back at the ⊕ junctions: once for attention (`residual + attn`), once for the MLP (`residual + mlp`).

        The straight vertical segments of the spine are skip connections: information travels up them unchanged, which is why early information is still available at the top. The attention and MLP blocks are side branches that leave the spine and rejoin it.

        ## The attention heads are a deck

        The triangular tile is the attention pattern — row `i`, column `j` shows how much position `i` attends to position `j`. The upper triangle is exactly zero because of the causal mask: a token can only look backward, never at the future. The stacked cards behind it are the other heads; scroll the mouse wheel over the deck to flip through heads. Each head learns its own attention pattern.

        ## Weights, operations, and the lens

        Tiles with heavy orange borders are weight matrices — the model's learned parameters. They ride directly on the line that uses them: Wq/Wk/Wv sit on the curves into q/k/v, W1 and W2 on the MLP path (each followed by its thin bias strip, showing the actual bias vector), Wo on the attention output, and the unembedding on the way into the logits. They only change during training.

        The small circled icons on the connecting lines are operations: ⊕ addition, × matrix multiply, a bell curve for layer norm, and a target for the cross-entropy loss. A nonlinearity appears as a badge on top of the tile it produces: the hockey-stick icon on `hidden` is the ReLU, and σ on the attention pattern is the masked softmax. Hover over any icon to see the operation's input and output tensors.

        The small readouts beside each spine tile are the logit lens: each one pushes that residual state through the model's own output head and shows the token it would predict from there. Watch the prediction sharpen as you read up the spine — the top reading is the model's actual prediction.

        The `current position token probabilities` display at the top shows a circle for each token in the vocabulary and the probability associated with each. A red circle is drawn around the token the model just sampled, which is added to the text on the next iteration. It is generally one of the more probable ones (see "sampling strategy" in docs for more information on how this selection is made).

        ## Saving

        Save the workspace to preserve the trained weights — they are stored in the workspace file and restored exactly on reopening.

        # Activities

        ## Activity 1: Train the model

        The model starts untrained. Click `Train...` in the control panel (or right-click the model's title tab and choose `Train...`), then press the run button and watch the training error fall. Stop when it flattens. The weight tiles visibly change as training runs, and the attention deck develops structure.

        Part of the text is held back for testing (see `Show train/test text`). The trainer reports error and accuracy on both texts, and plots the testing error as a second line. The testing error usually falls for a while and then climbs again as the model starts to memorize the training text rather than learn patterns that carry over: this is overfitting. To try again, press the dice button in the trainer (or `Reset weights` in the control panel) to start over from new random weights. `Trainer properties` sets how often the model is tested, whether accuracy is computed, and when training stops by itself.

        ## Activity 2: Generate text

        1. Type a prompt in the `Text inputs` component
        2. Click `Run` (or `Step`) in the main toolbar
        3. Each workspace step runs the full model on the current context and samples one new token

        There is no start or stop mode: the model writes whenever the workspace runs and there is text to continue. Pause the workspace to edit the text; the next `Play` continues from your edit.

        Tokens you type that aren't in the vocabulary are ignored. The message below `Text inputs` turns amber when there is no usable prompt, explains when no token is recognized and identifies ignored tokens (the vocabulary comes from the training text — see `Show vocabulary`).

        ## Activity 3: Step through the computation, one operation at a time

        Right-click the model:

        - `Step forward pass one op` runs a single operation of the forward pass. The active operation's glyph lights up, and every tile the computation hasn't reached yet is dimmed. Step repeatedly and watch values flow from the embeddings up to the probabilities.
        - `Step training one op` walks an entire training step: the forward pass op by op, then the loss, then every gradient in reverse order back down the same diagram, and finally the optimizer update (weight tiles flash as they change). Turn on `Show last training gradients` to see the gradient values themselves flowing backward through the tiles.
        - `Finish current step walk` completes a walk you started.

        With the model selected, the keyboard shortcuts F and B do this quickly.

        ## Explore further

        - Right-click a tile to trace its data-flow paths through the diagram, plot its values, or clear, randomize, and nudge a weight matrix.
        - Double-click a tile to open its dialog: rename it, read its values, or edit a weight matrix cell by cell.
        - Hover over any cell to read its exact value; drag tiles to rearrange the diagram.
        - Adjust `Temperature` and the sampling strategy in the control panel and compare generated text.
        - Try more heads or layers in the startup dialog. With two layers you can watch the logit lens improve across both.

        # Credits

        This simulation was developed with funding support from [UC Online](https://uconline.edu/).

        Designed by Jeff Yoshimi and Yulin Li. Thanks to Sergio Ponce de Leon, Ben Fried, and many students at UC Merced for helping with the design.

        """.trimIndent()
