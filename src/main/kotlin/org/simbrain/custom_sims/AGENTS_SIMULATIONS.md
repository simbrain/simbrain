# Simulation Creation Guide for AI Assistants

This guide helps AI coding assistants create and modify custom simulations in Simbrain.

## Quick Start

1. Create `.kt` file in `simulations/{category}/`
2. Register in `RegisteredSimulations.kt`
3. Test: `./gradlew runSim -PsimName="Your sim name"`

## File Organization

After the package declaration and imports, start a simulation file with its `val mySimulation = newSim { ... }` declaration. Put simulation-scoped helper types and functions below that declaration so readers encounter the simulation setup first. Kotlin permits top-level declarations to reference helpers defined later in the file; move a helper into a separate file instead when it is independently reusable.

## Basic Structure

```kotlin
val mySimulation = newSim {
    workspace.clearWorkspace()
    
    // Add components
    val networkComponent = addNetworkComponent("Network")
    val network = networkComponent.network
    
    // Build network, add neurons, connections...
    
    // Position in GUI
    withGui {
        place(networkComponent, 0, 0, 400, 400)
    }
    
    // Create couplings
    with(couplingManager) {
        neuron couple timeSeries
    }
    
    // Add documentation
    addSidebarInfo("""
        # My Simulation
        Description...
    """)
}
```

## Registration

In `RegisteredSimulations.kt`:

```kotlin
val simulations = dir("Simulations", alphabetical = true) {
    dir("Category name") {
        item("Menu item name") { mySimulation }
    }
}
```

- `dir()` creates submenu
- `item()` creates menu item
- Labels used for menu and command-line
- Avoid duplicate labels
- Use sentence case for submenu and simulation labels, per "UI Text Capitalization" in `simbrain/AGENTS.md`

## Finding Templates

Don't memorize - discover existing simulations:

```bash
# See all simulations
read_file: "custom_sims/RegisteredSimulations.kt"
list_dir: "custom_sims/simulations/neuroscience/"

# Find similar patterns
grep: "addOdorWorldComponent" "custom_sims/simulations/"
grep: "SupervisedModel" "custom_sims/simulations/"
```

**Simple templates to study:**
- `neuroscience/SpikingNeuronSim.kt` - Basic network + plots
- `backprop/xorSim.kt` - Supervised learning
- `braitenberg/pursuer.kt` - Embodied agent
- `behaviorism/ClassicalConditioning.kt` - Custom updates

## Common Patterns

**Network + Plots:**
```kotlin
val neuron = network.addNeuron { label = "Output" }
val timeSeries = addTimeSeriesComponent("Activity", "Series")
with(couplingManager) {
    neuron couple timeSeries.model.timeSeriesList[0]
}
```

**Supervised Learning:**
```kotlin
val inputLayer = NeuronGroup(2).apply { isClamped = true }
val outputLayer = NeuronGroup(1).apply { updateRule = SigmoidalRule() }
val sm = SupervisedModel(inputLayer, outputLayer)
sm.trainingSet = TrainingDataset(inputs, targets)
```

Rows can be given as `List<List<Double>>` (copied into arrays) or as `MutableList<DoubleArray>`, which the dataset
stores directly; use `DoubleArray` rows for large datasets.

**Embodied Agent:**
```kotlin
val odorWorld = addOdorWorldComponent("Environment")
val agent = odorWorld.world.addEntity(100, 100, EntityType.Mouse)
val sensor = agent.addObjectSensor(EntityType.Swiss, 10.0, 0.0, 45.0)
// Couple sensor to network neurons
```

**Grid movement and mazes:**
```kotlin
odorWorld.world.generateMaze(5, 5, cellSizeInTiles = 2, seed = 42L)
agent.movementMode = MovementMode.GRID
agent.gridSpeed = 8.0                        // pixels per update; at or above the cell size a step is instant
agent.stepOneCell(GridDirection.NORTH)       // instant, returns false if blocked
agent.queueGridSteps {                       // one cell per update; each step returns false when blocked
    north(2)
    while (east()) { }                       // walk to the wall
    if (canStep(GridDirection.SOUTH)) south() else west()
}
agent.walkGridSteps { east() }               // suspending form; not from inside an update action
```
The block is resumed by the entity's own updates, so only its step calls should suspend inside it. Plans run
while the workspace iterates, after manual keys and before the entity's NPC behavior. Behaviors (`Pursue`,
`Evade`, `Wander`) path-find over the cell graph in grid mode and set `gridSpeed` from their max speed.

**Custom Updates:**
```kotlin
network.updateManager.addAction(updateAction("Custom Learning") {
    // Runs each iteration
})
```

**Neuron collection layout (spacing and multi-layer subnetworks):**

Changing `betweenNeuronInterval` or other layout spacing after a `NeuronCollection` or subnetwork is built requires more than assigning the property. `setLayoutBasedOnSize()` configures the layout object and lays out neurons once; you still need `applyLayout()` so neuron positions update at the collection's current location.

For subnetworks with multiple layers (`CompetitiveNetwork`, `SOMNetwork`, etc.), also re-run alignment and offset after relayouting every layer. Otherwise layers overlap or drift apart.

```kotlin
collection.betweenNeuronInterval = 30
collection.setLayoutBasedOnSize()
collection.applyLayout()
```

```kotlin
alignNetworkModels(inputLayer, outputLayer, Alignment.VERTICAL)
offsetNeuronCollections(inputLayer, outputLayer, Direction.NORTH, gap)
```

**Kotlin shadowing:** if a local variable has the same name as a subnetwork field (for example `val competitive = CompetitiveNetwork(...)` and the `competitive` neuron group inside it), `competitive.betweenNeuronInterval` inside `apply { }` refers to the network, not the neuron collection. Use `this.competitive`, rename the local variable, or call an extension on the subnetwork type.

Shared helpers and defaults for competitive/SOM menu sims live in `SimulationLayoutUtils.kt` (`applySimulationLayout()`, `SIM_NEURON_INTERVAL`, `COMPETITIVE_LAYER_GAP`). For SOM sims, pass separate `inputNeuronInterval` and `somNeuronInterval` when the map needs more room for labels; layer gap is half the laid-out SOM group height plus `SOM_LAYER_GAP_EXTRA` (100px). Good single-layer examples: `hebb/HopfieldPatterns.kt`, `hebb/DiscreteHopfieldSim.kt`.

**Reopenable (with custom updates/panels):**
```kotlin
val mySim = newSim("unique_id") {
    // Create components
    setupDynamicElements(workspace)
}.registerReopenFunction { workspace ->
    setupDynamicElements(workspace)
}
```

Give every simulation an id. Without one, the save dialog warns that control panels and custom update actions will not be restored. An id alone silences nothing: the warning also requires a reopen function.

**Simulation-only types in dropdowns:** annotate a rule or other `CopyableObject` type with `@HiddenTypeOption` to keep it out of property editor type dropdowns by default, then expose it from the simulation body. The exposed set lives on the workspace, is saved with it, and is reset by `clearWorkspace()`, so call `exposeTypes` after any clear.
```kotlin
val mySim = newSim("unique_id") {
    workspace.clearWorkspace()
    exposeTypes(MySpecialRule::class)
    // ...
}
```

## Component API

**Adding components:**
```kotlin
addNetworkComponent("Name")
addOdorWorldComponent("Name")
addTimeSeriesComponent("Name", "Series")
addProjectionPlot("Name")
addImageWorld("Name")
addDataWorldComponent("Name", rows, cols)
```

**Positioning:**
```kotlin
withGui {
    place(component, x, y, width, height)
    // Get coordinates by arranging manually in GUI
    // Hover over borders to see coordinates
}
```

Use the shared simulation layout helpers in `SimulationLayoutUtils.kt` for desktop component spacing. The standard gap between internal frames is `SIM_WINDOW_GAP` (10px). Prefer formulas using that constant over literal `0`, `5`, or `10` coordinates so future spacing changes are centralized.

```kotlin
withGui {
    place(networkComponent, SIM_WINDOW_GAP, SIM_WINDOW_GAP, 400, 400)
    place(plotComponent, SIM_WINDOW_GAP + 400 + SIM_WINDOW_GAP, SIM_WINDOW_GAP, 400, 400)
}
```

When a control panel determines the location of another window, pack it before reading its dimensions. `createControlPanel` contents are added on the Swing dispatcher, so use `awaitLayout()` before `rightEdgeWithGap()` or `bottomEdgeWithGap()`.

```kotlin
withGui {
    val controlPanel = createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
        addButton("Run") { /* ... */ }
    }.awaitLayout()
    place(networkComponent, controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP, 600, 600)
}
```

If the left column contains a control panel above a wider network or plot, anchor the right column to the wider of the two. This prevents overlap when the control panel is wider on one platform and prevents oversized gaps when the visual panel is wider.

```kotlin
withGui {
    val controlPanel = createControlPanel("Controls", SIM_WINDOW_GAP, SIM_WINDOW_GAP) {
        addButton("Run") { /* ... */ }
    }.awaitLayout()
    val networkWidth = 400
    controlPanel.setLocation(controlPanel.centeredXInColumn(SIM_WINDOW_GAP, networkWidth), SIM_WINDOW_GAP)
    val rightColumnX = max(controlPanel.rightEdgeWithGap(), SIM_WINDOW_GAP + networkWidth + SIM_WINDOW_GAP)
    place(networkComponent, SIM_WINDOW_GAP, controlPanel.bottomEdgeWithGap(), networkWidth, 400)
    place(worldComponent, rightColumnX, SIM_WINDOW_GAP, 600, 600)
}
```

For custom internal frames created directly with `GenericJInternalFrame.setBounds(...)`, apply the same `SIM_WINDOW_GAP` formulas as with `place(...)`; those frames are easy to miss in broad layout passes.

For network-internal layouts, remember that `setLocation(x, y)` uses model coordinates and screen elements are centered on those coordinates. If labels or connector widgets overlap, use debug output from the network panel or a UI snapshot to tune model coordinates, then commit the resulting explicit positions. CNN examples often need more clearance than raw layer centers suggest because convolution connectors draw kernel previews and labels at the midpoint of the connector.

### UI Snapshots

The UI snapshot harness can render Swing/Piccolo layouts without manually opening the full application. Snapshot definitions live in `src/snapshots/kotlin/org/simbrain/util/uisnapshot/` and implement `UiSnapshotDef`.

Run a snapshot with:

```bash
./gradlew uiSnapshot -PsnapshotDef=org.simbrain.util.uisnapshot.KitchenSinkSnapshot
```

Useful options:

```bash
./gradlew uiSnapshot -PsnapshotDef=org.simbrain.util.uisnapshot.SomeSnapshot -Pscale=2 -Popen=true
```

For simulation layout work, write a temporary snapshot definition that builds just the relevant `NetworkPanel`, dialog, or component. Use it to check clearance, label overlap, and frame spacing before asking for manual screenshots. Generated images are written to `build/ui-snapshots/`.

A snapshot of one simulation's layout is scaffolding: delete it before committing, and commit only the positions it helped you choose. The root `AGENTS.md` says when a snapshot is worth keeping. This renders a simulation's network without opening the desktop:

```kotlin
class MySimLayoutSnapshot : UiSnapshotDef {
    override val name = "my_sim_layout"

    override fun build(): Component {
        val scope = SimulationScope()
        runBlocking { mySim.task.invoke(scope, null) }
        val component = scope.workspace.componentList.filterIsInstance<NetworkComponent>().first()
        val panel = NetworkPanel(component).apply { preferredSize = Dimension(700, 700) }
        SwingUtilities.invokeAndWait {
            JDialog().apply { contentPane = panel; pack() }
            panel.network.events.zoomToFitPage.fire()
        }
        return panel
    }
}
```

**Couplings:**
```kotlin
with(couplingManager) {
    neuron couple timeSeries.model.timeSeriesList[0]
    sensor.getProducer(ObjectSensor::currentValue) couple 
        neuron.getConsumer(Neuron::addInputValue)
}
```

A coupling between two objects of the same network is a `NetworkCoupling`, a network model that the network draws as an arrow, updates, and saves. Add one with `network.addCoupling`, which takes the transforms in order after the producer and consumer:
```kotlin
with(couplingManager) {
    network.addCoupling(
        group.getProducer(group::activationArray),
        neuron.getConsumer(neuron::addInputValue),
        MeanOperation()
    )
}
```
`NetworkCoupling(source, target)` picks the attributes and any transform needed by itself, as `Connect > Connect selected objects with coupling` does.

**Control Panels:**
```kotlin
withGui {
    createControlPanel("Control Panel", x, y) {
        addCheckBox("Label", initialValue, toolTip = "...") { checked -> /* handler */ }
        addFormattedNumericTextField("Label", initValue, toolTip = "...") { value -> /* handler */ }
        addSlider("Label", min, max, initial, tickSpacing, toolTip = "...") { value -> /* handler */ }
        addButton("Label") { /* handler */ }.apply { toolTipText = "..." }
        addComboBox("Label", options, selected, toolTip = "...") { value -> /* handler */ }
        addComponent(customSwingComponent)
        addSeparator()
        addLabel("Text")
    }
}
```

Use `createControlPanel`'s `addButton`, `addSeparator`, and related helpers for ordinary controls. They
handle the panel's native vertical layout and asynchronous Swing setup. Add a custom Swing component only
when the standard controls cannot express the UI; give any status component a fixed preferred size so
changing its text cannot resize the internal frame. After creating a panel, call `awaitLayout()` before
placing another component relative to it with `rightEdgeWithGap()` or `bottomEdgeWithGap()`.

Good examples: `braitenberg/Braitenberg.kt`, `demos/view3dDemo.kt`

Put reset controls (`Reset`, `Reset Network`, and the like) last in the panel, below their own `addSeparator()`,
so they are not pressed by accident in the middle of a workflow.

Show or hide an optional window or display with a checkbox labeled `Show X`, not a button whose label flips
between `Show X` and `Hide X`. A checkbox shows the current state at a glance, while a flipping label leaves
it unclear whether it names the state or the action. This covers windows (plots, custom frames) as well as
overlays inside a view (grids, trails). Keep the checkbox in sync with the window: make the window
non-closable (`isClosable = false` on its frame) so the checkbox is the only way to hide it, or, for a custom
frame that stays closable, uncheck the box when the frame closes. Hide a workspace component with
`isGuiOn = false` to keep its data, or remove it if it should cost nothing while hidden. Use a button only for a one-shot action that
opens a new window or dialog each time, such as `Show correlations` or `Open Trainer`.

```kotlin
addCheckBox("Show spikes", false, toolTip = "Show a raster plot of the spikes.") { visible ->
    withContext(Dispatchers.Swing) { raster.isGuiOn = visible }
}
```

Give every simulation-specific interactive control-panel control a concise tooltip, including buttons, text fields, formatted numeric fields, checkboxes, combo boxes, and sliders. For labelled controls, apply an explanatory tooltip to both the control and its label: pass `toolTip = "..."` to `addTextField(...)`, `addFormattedNumericTextField(...)`, `addComboBox(...)`, `addCheckBox(...)`, `addSlider(...)`, and `addSliderWithTextField(...)`, which set it on both; `addTextField` and `addComboBox` also accept `labelToolTip = "..."` when the label needs different text. Setting `.toolTipText` on the returned component covers only the component, not its label. For buttons, use `addButton(...) { ... }.apply { toolTipText = "..." }`; `EvolutionControlPanel.addButton` takes `toolTip = "..."`. Write tooltips as full sentences ending with a period. Describe actions in the imperative ("Run one training step.", not "Runs one training step."); describe value controls such as fields and sliders by what the value is ("Learning rate for the critic weights."). When a control only takes effect while the simulation runs, say so in the tooltip, for example "Check this and press Run to ...". Tooltips support quick discovery; the sidebar must provide the complete workflow and a separate scan-friendly line for every control, including controls in dialogs opened from the panel.

## Documentation

When documenting a simulation control panel, include a `# Control Panel` or `## Control Panel Settings` section. Use a separate bullet or paragraph for every visible control, including buttons and dialog controls, describing its purpose and any important outcome or workflow. This is the standard for simulations with interactive controls, not an optional extra.

Simulation documentation may be added with `addSidebarInfo(...)` or a doc viewer when appropriate. Use one coherent documentation block per simulation and follow the standard template below unless there is a clear reason to deviate.

```kotlin
addSidebarInfo("""
    # Simulation Title
    Brief description.
    
    # Simulation Details
    Technical details...
    
    # Activities

    ## Activity 1: Short descriptive title
    1. Click `Run`
    2. Observe...

    ## Explore further
    - Open-ended things to try...
""", width = 300)
```

Supports markdown, LaTeX math, code blocks.

Do not set `initiallyOpened` on `addSidebarInfo(...)` unless a simulation has a specific reason to override the application default. The default comes from `WorkspacePreferences.showSimulationInfoByDefault`, so ordinary simulations should leave the info dock open/closed according to the user's workspace preference.

Good examples to study:
- `psychology/spiveyNet.kt`
- `neuroscience/StdpSim.kt`
- the reservoir simulations

Standard template and intent:

- `# Simulation Name`
  Brief explanation of the simulation. Be clear and concise. Length depends on the simulation: paper-based models may need more context; simpler sims may only need a few sentences.
  Open with the point of the simulation in plain language, before any science. Keep background brief and get to the model quickly. Put qualifications last in the intro, and simplifications in `# Simulation Details`. `psychology/MirrorLearning.kt` is a model intro.
- `# Simulation Details`
  Technical background and specifics of the simulation. Use `##` subsections when needed.
- `## Control Panel Settings`
  Required subsection for simulations with control panels. Place it near the top of the documentation or use a top-level `# Control Panel` when the controls are central to the workflow. Give every visible control its own line; explain what it changes, what it opens, and what the user should expect from it. Put this section before `# Activities` so readers can consult the control reference before following the workflow.
- `# Activities`
  How to run the simulation and what the user should try, as numbered activities:
  - Give each separate thing to do its own `## Activity N: Title` subsection, with a short title saying what the activity does. When there is only one, use `## Activity: Title` with no number. Steps always go inside an activity, never directly under `# Activities`.
  - Number steps only when they are done in order. Put observations for a step as indented bullets under it.
  - End an activity with what the user should see when that outcome is known to happen.
  - When a step stands for something in the model's story, say so in plain terms ("This models the child watching the adult"), even if it seems redundant. This matters most in the first activity and when the action is unusual.
  - When an activity's point is not obvious from its steps, open with a sentence saying what it should give a feel for, for example how a raster plot shows two populations coming to predict each other.
  - Put open-ended suggestions in a final unnumbered `## Explore further` list.
  - Keep reference material, such as metric definitions, in `# Simulation Details`, not in an activity.
- `# Links`
  Optional. Include links to demos or related material, with one or two sentences explaining what each link shows.
- `# References`
  Optional. Include when relevant. Use APA style, and embed the link in the paper title.
- `# Credits`
  Optional. List contributors one per line, in alphabetical order by name when contribution order is otherwise equal. Embed links to personal sites when available.

Guidance for section content:
- Background can go in the introduction or in a `##` subsection if it is needed to understand the simulation.
- Shared background does not need to be repeated in every simulation. If one simulation in a directory establishes the context, later simulations can refer back to it.
- Not all background belongs in the intro; some background fits better in `# Simulation Details`.

Do **not** add a separate `Architecture`, `Pipeline`, or component-by-component structure section by default. In most simulations the network or processing structure is already visually clear in the workspace, so listing it again is usually redundant.

Only include a structure/architecture explanation if it is genuinely important for operating or interpreting the simulation and is not already obvious from the visual layout. Prefer conceptual descriptions of what to observe over layer-by-layer or component-by-component lists. Implementation details are appropriate when they are the point of the simulation, for example a pure-network implementation of a dynamical system or an analysis that depends on a specific hidden representation. If you think such a section would materially help, explain why and check with the user before adding it.

Style notes:
- When discussing a specific configuration, button, neuron, number, simulation, or section, use inline code.
- Italicize paper titles.
- Use APA in-text citations and references.
- Prefer linking first mentions to relevant docs pages when useful, for example `[ImageWorld](https://docs.simbrain.net/docs/worlds/imageworld.html)`.

Markdown reminders:
- `_word_` or `*word*` for italics
- `__word__` or `**word**` for bold
- `` `word` `` for inline code

### Links to Headings and Other Simulations

- To a heading in the same document: `[Activities](#activities)`. Anchors are made from the heading text as on GitHub: lower case, no punctuation, hyphens for spaces. `## Activity 1: Train the network` is `#activity-1-train-the-network`.
- To another simulation: `[XOR](sim:XOR)`, using its exact name in `RegisteredSimulations.kt`. A name with spaces needs angle brackets: `[Evolve XOR](<sim:Evolve XOR>)`. Leave the brackets out when there are no spaces, since the link is dead with them. Clicking the link asks the user whether to open the simulation.

Link another simulation where it is first mentioned, and again where the reader is told to go to it, rather than writing out its menu path. In a series meant to be done in order, end the activities with a `**Next:**` line that links the next simulation.

`DocLinksTest` checks these links in all simulation documentation, so it fails when a simulation or heading that something links to is renamed.

### Adding Images to Documentation

Images can be embedded in sidebar documentation using the `//localfiles/` path prefix:

1. Create a subdirectory in `simulations/images/` for your simulation (e.g., `simulations/images/mySimulation/`)
2. Place your image files in this directory
3. Reference images in markdown using either:
   - Standard markdown: `![Alt text](//localfiles/simulations/images/mySimulation/image.png)`
   - HTML with size control: `<img src="//localfiles/simulations/images/mySimulation/image.png" width="400" alt="Alt text" />`

**Example:**

```kotlin
addSidebarInfo("""
    # My Simulation
    
    Here's a diagram showing the structure:
    
    <img src="//localfiles/simulations/images/mySimulation/diagram.png" width="400" alt="Network structure" />
    
    The image above illustrates...
""")
```

Use HTML `<img>` tags with `width` attribute to control display size without modifying the original image files.

See `irisSim.kt` or `CorticalLayers.kt` for complete examples.

### Interactive Web Supplements

Some simulations depend on dynamics that are hard to see in the workspace, such as weight vectors moving in a high-dimensional space. For these, a short interactive web page can supplement the sidebar. The model example is the tutorial for `demos/competitiveSim.kt` and `demos/competitiveGridSim.kt`, published at [simbrain.net/misc/competitive_game](https://simbrain.net/misc/competitive_game/).

#### Where it lives

Put the page in the `www.simbrain.net` repository as `misc/<name>/index.html`. It should be one self-contained HTML file with inline CSS and JavaScript and no build step. Jekyll copies `misc` folders without front matter as is, and `README.md` files there are excluded from the site. Pushing to `main` deploys, so do not commit or push without the user's approval. Add a `README.md` beside the page that says what the page is and where its numbers came from. Material cut during revision can go in an `archive.html` in the same folder.

#### Match the simulation exactly

Reimplement the simulation's actual update rule in JavaScript, with the same parameters, after reading the Kotlin source. Use the simulation's names and visual vocabulary: the same pattern names, the same button names (`Train`, `Reset`), and circles for nodes. Any success rate or number quoted on the page or in the sidebar should be measured with the real Simbrain classes, for example in a temporary JUnit test that runs many random starts. Delete that test afterward. When a view projects a high-dimensional space to 2D, use a fixed linear projection, compute everything in the full space, and say so in a caption.

#### Writing style

Keep the page spare. Include only what a student needs to play and understand the simulation, and add more only when the user asks for it. Write in narrative paragraphs. Avoid bullet lists and bold text; use a list only for a few truly parallel items, such as settings to try. Refer to simulations by their italicized menu path, for example *Simulations › Competitive › Competitive network (simple)*.

#### Structure

A structure that works:

1. Title and a lede that opens with "Supplemental material for the Simbrain simulation …", gives the menu path, and names related simulations the page also applies to.
2. Background: what the model does and the dynamics that drive it, in a paragraph or two.
3. The setup: the patterns and the update rule, specific to this simulation.
4. The interactive bench: the same controls as the simulation's control panel, a clear goal, and simple feedback such as a score and a win message. Put detail views, such as a table of net inputs, in a collapsed `<details>` block.
5. How to play: what fails and why, what works and why, and which settings in Simbrain's property editor reveal the dynamics (for example, what happens when normalization is turned off).
6. Discussion: a few general lessons.

#### Link both ways

The sidebar's intro paragraph should link to the page early, and the page should name the simulation and its menu path at the top. Keep the two consistent: when the patterns, rates, or workflow change in one, update the other.

#### Review before publishing

Iterate on a private preview with the user before writing to the site repository. The page is for students, so get the goal, the labels, and the explanations right before polishing the visuals.

## Testing

**From GUI:** Run Simbrain, navigate to `Simulations` menu

**From command line:**
```bash
./gradlew runSim -PsimName="My Simulation Name"

# With options
./gradlew runSim -PsimName="Name" -PoptionString="param1:param2"
```

For headless options, parse `optionString` parameter in `newSim` (see `evolution/CowGrazing.kt`).

## Best Practices

- Start with a template - find similar simulation and copy
- Do not use code comment separators of any kind (for example `// ----- Section -----`, `// --- Section ---`, `// ========`, or `// ── Section ─────────────────`)
- Batch add neurons: `network.addNeurons(List(100) { Neuron() })`
- Get layout coordinates by arranging manually in GUI first
- Wrap GUI code in `withGui { }` for headless compatibility
- Always call `workspace.clearWorkspace()` at start
- Test save/reopen if using custom updates or control panels
- A simulation is marked clean when its body returns. If it keeps working in the background after that (pretraining, a first step), call `workspace.markClean()` when that work finishes, or opening it will count as unsaved work
- Control panels should not include a title label or top separator — the panel title is set via `createControlPanel("Title", ...)` and shown in the window frame
- Use `showResults(title) { section(...) { row(label, value) } }` from `org.simbrain.util` to display analysis results that fit a label and value layout (accuracies, distances, benchmark sweeps), `showMessage(text)` for short prose, and `showText(text, title)` for long free-form text. Do not print results to the console or embed them in the control panel

## Game Dynamics

Simple game elements, such as a goal, a score, or a challenge, can make a simulation more fun, as in the
competitive simulations. Add one only when it comes naturally from the simulation's own dynamics and teaches
something about them. Propose it to the user first and build it only once they approve; do not force a game onto a
simulation that does not suggest one.

## Interface Design

Base visual and interaction choices on established usability guidance rather than taste, and say which principle
supports each choice when proposing it. Useful sources are Nielsen's usability heuristics (visibility of system
status, recognition rather than recall, error prevention, consistency) and WCAG for contrast and color.

- **Text on the network:** use the theme's text color (`NetworkTextObject.color = null`). WCAG asks for 4.5:1
  contrast for normal text and 3:1 for large text; light colors such as orange or yellow on white fail.
- **Color carries meaning:** reserve color for states such as correct and wrong, and never use color alone. Pair it
  with a word or symbol, since about 1 in 12 men has red-green color blindness.
- **Status words:** short labels (one or two words) can be bold all caps, such as `✓ CORRECT` in dark green and
  `✗ WRONG` in dark red. Keep sentences in sentence case.
- **Reminders over recall:** when a task has rules a student must keep in mind, show the current state (inputs so
  far, correct answer, network answer) on the network, and set the rule apart near the top of the sidebar. A rule
  short enough for one line can go on the network too.
- **Show, don't tell:** prefer graphical feedback on the network, such as a line that turns solid when a gate opens
  or a flash where weights change, over text messages that narrate what happened.

The Leabra simulations share helpers for this in `simulations/leabra/LeabraSimUtils.kt` (`leabraMessage`,
`resultLabel`, `showResult`, `flashWeights`, `showDopamineAndGatingRanges`). `simulations/leabra/AxSequenceStrip.kt`
has overlays drawn on the 1-2-AX network: a sequence strip, a dopamine badge, and gate lines.

## Custom Overlays

Simulations can add custom graphics overlays to component canvases using Piccolo2D's `PNode`. This allows flexible visualization of simulation-specific data like learned weights, activation patterns, or annotations.

When an overlay's state changes, call its `repaint()` as well as setting the state. `invalidatePaint()` alone may not
redraw until something else on the canvas changes.

**OdorWorld overlay example** (from `rl/actorCritic.kt`):
```kotlin
val overlay = object : PNode() {
    override fun paint(paintContext: PPaintContext) {
        val graphics = paintContext.graphics
        // Custom drawing code using graphics
    }
}.apply {
    pickable = false
    setBounds(0.0, 0.0, world.width, world.height)
}

withGui {
    (getDesktopComponent(odorWorldComponent) as OdorWorldDesktopComponent).apply {
        worldPanel.canvas.layer.addChild(world.tileMap.layers.size, overlay)
    }
}
```

**Network overlay** (similar pattern):
```kotlin
withGui {
    val networkPanel = getNetworkPanel(networkComponent)
    networkPanel.canvas.layer.addChild(overlay)
}
```

The overlay's `paint` method is called each time the canvas repaints, allowing dynamic visualization that updates with the simulation.

## Tips

**Image Worlds:** Album starts with blank canvas at index 0, delete if unwanted
**Odor Worlds:** `place()` positions window not world; set world size separately
**Performance:** Use batch operations for many neurons (see `spikingNetworkSimulation.kt`)

## Verification Checklist

- [ ] File in `simulations/{category}/` directory
- [ ] Registered in `RegisteredSimulations.kt` with import
- [ ] Runs from command line: `./gradlew runSim -PsimName="Label"`
- [ ] Documentation included (sidebar or doc viewer)

## Resources

- [Simulations Documentation](https://docs.simbrain.net/docs/simulations/)
- [Kotlin Documentation](https://kotlinlang.org/docs/home.html)
- Example simulations: `neuroscience/SpikingNeuronSim.kt`, `backprop/xorSim.kt`, `braitenberg/pursuer.kt`
