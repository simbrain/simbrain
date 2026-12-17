package org.simbrain.workspace.gui

import com.formdev.flatlaf.FlatLaf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.withContext
import net.miginfocom.swing.MigLayout
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea
import org.pmw.tinylog.Logger
import org.simbrain.console.CommandConsolePanel
import org.simbrain.console.savedCommandHistory
import org.simbrain.custom_sims.NewSimulation
import org.simbrain.custom_sims.simulations
import org.simbrain.docviewer.DocViewerViewPanel
import org.simbrain.docviewer.findSimulationByName
import org.simbrain.util.*
import org.simbrain.util.genericframe.GenericFrame
import org.simbrain.util.genericframe.GenericJInternalFrame
import org.simbrain.util.piccolo.processPiccoloChanges
import org.simbrain.util.propertyeditor.TypeOptionVisibility
import org.simbrain.util.widgets.ProgressWindow
import org.simbrain.util.widgets.ShowHelpAction
import org.simbrain.util.widgets.ToggleButton
import org.simbrain.util.widgets.applyLafSyntaxTheme
import org.simbrain.workspace.Workspace
import org.simbrain.workspace.WorkspaceComponent
import org.simbrain.workspace.WorkspacePreferences
import org.simbrain.workspace.couplings.Coupling
import org.simbrain.workspace.gui.SimbrainDesktop.applyThemeIfChanged
import org.simbrain.workspace.gui.SimbrainDesktop.canSave
import org.simbrain.workspace.updater.PerformanceMonitor
import org.simbrain.world.textworld.gui.TextWorldPanel
import java.awt.*
import java.awt.event.*
import java.beans.PropertyVetoException
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.*
import javax.swing.JSplitPane.DIVIDER_LOCATION_PROPERTY
import javax.swing.event.*

/**
 * Creates a singleton Swing-based environment for working with a workspace.
 *
 *
 * @author Matt Watson
 * @author Jeff Yoshimi
 */
object SimbrainDesktop {

    init {
        try {
            if (Utils.isMacOSX()) {
                System.setProperty("apple.laf.useScreenMenuBar", "true")
                System.setProperty("com.apple.mrj.application.apple.menu.about.name", "Simbrain")
                System.setProperty("apple.awt.application.name", "Simbrain")
            }
            if (Utils.isLinux()) {
                UIManager.put("DesktopPaneUI", "javax.swing.plaf.basic.BasicDesktopPaneUI")
            }
            setupLookAndFeel(WorkspacePreferences.themeMode)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        // Apply theme changes committed in the Workspace Preferences dialog, and follow the OS
        // appearance live while in System mode (macOS fires this when system dark mode is toggled).
        WorkspacePreferences.registerChangeListener { applyThemeIfChanged() }
        Toolkit.getDefaultToolkit().addPropertyChangeListener("apple.awt.application.appearance") {
            applyThemeIfChanged()
        }
    }

    val workspace = Workspace()

    val desktopPane: JDesktopPane = JDesktopPane().apply { desktopManager = AspectLockingDesktopManager() }

    /**
     * Name to display in Simbrain desktop window.
     */
    private val FRAME_TITLE = BuildInfo.applicationTitle

    /** Owns the desktop's own EDT updates, which live as long as the application. */
    private val desktopUi = UiScope()

    /**
     * The frame that will hold the workspace.
     */
    val frame: JFrame = JFrame(FRAME_TITLE)

    /**
     * Manager for onboarding popups
     */
    val onboardingManager = OnboardingPopupManager(frame)

    /**
     * Associates workspace components with their corresponding desktop components.
     */
    private val workspaceComponentDesktopComponentMap = CompletableDeferredHashMap<WorkspaceComponent, DesktopComponent<*>>()

    /**
     * Reference to the last internal frames that were focused, so that they can get the focus when the next one is
     * closed.
     */
    private val lastFocusedStack = Stack<DesktopComponent<*>>()

    /**
     * The x offset for popup menus.
     */
    private const val MENU_X_OFFSET = 5

    /**
     * The y offset for popup menus.
     */
    private const val MENU_Y_OFFSET = 53

    /**
     * The default serial version ID.
     */
    private const val serialVersionUID = 1L

    /**
     * Initial indent of entire workspace.
     */
    private const val WORKSPACE_INSET = 80

    /**
     * After placing one simbrain window how far away to put the next one.
     */
    private const val DEFAULT_WINDOW_OFFSET = 30

    /**
     * Cached context menu.
     */
    private var contextMenu: JPopupMenu? = null

    var wsToolBar = JToolBar()

    lateinit var infoDockButton: AbstractButton

    val screenSize = Toolkit.getDefaultToolkit().screenSize

    val sideDockSplitter = SimbrainDesktopDock(
        mainComponent = desktopPane,
        dockComponent = DocViewerViewPanel().apply {
            workspace.infoDoc.events.renderedTextChanged.on(Dispatchers.Swing) {
                text = it
                renderedTextPanel.caretPosition = 0
            }
        },
        orientation = JSplitPane.HORIZONTAL_SPLIT,
        defaultSize = (screenSize.width * .2).toInt()
    ).apply {
        // A user who opens the sidebar after the hint pointed at the info button gets the hint about the guide itself
        dockComponent.addComponentListener(object : ComponentAdapter() {
            override fun componentShown(e: ComponentEvent?) {
                if (guideHintPointsAtButton && onboardingManager.isShowing(SIMULATION_GUIDE_HINT)) {
                    showSimulationGuideHint()
                }
            }
        })
    }

    private const val WELCOME_HINT = "welcome_hint"

    private const val SIMULATION_GUIDE_HINT = "simulation_guide_hint"

    private var guideHintPointsAtButton = false

    /**
     * On startup, suggest running a simulation as the way to begin.
     */
    private fun showWelcomeHint(): Unit = swingInvokeLater {
        onboardingManager.showPopup(
            PopupConfig(
                title = "Welcome to Simbrain",
                message = "To get started, choose a simulation from the Simulations menu in the menu bar and run it.",
                targetComponent = desktopPane,
                targetBounds = Rectangle(0, 0, 10, 10),
                suppressionKey = WELCOME_HINT,
                condition = { workspace.componentList.isEmpty() },
                style = PopupStyle.INFO
            )
        )
    }

    /**
     * When a simulation with an Activities section opens, point the user to it, either in the open sidebar or
     * through the button that opens the sidebar.
     */
    fun showSimulationGuideHint(): Unit = swingInvokeLater {
        frame.validate()
        val dock: JComponent = sideDockSplitter.dockComponent
        val hasActivities = workspace.infoDoc.text.contains("# Activities")
        guideHintPointsAtButton = !dock.isVisible
        val config = if (dock.isVisible) {
            PopupConfig(
                title = "Simulation guide",
                message = "This panel explains the simulation. We suggest you start by scrolling down to the " +
                        "Activities section and following the steps.",
                targetComponent = dock,
                targetBounds = Rectangle(0, dock.height * 2 / 3, dock.width, 1),
                placement = PopupPlacement.RIGHT,
                suppressionKey = SIMULATION_GUIDE_HINT,
                condition = { hasActivities },
                style = PopupStyle.INFO
            )
        } else {
            PopupConfig(
                title = "Simulation guide",
                message = "Click this button to open a guide to this simulation.",
                targetComponent = infoDockButton,
                placement = PopupPlacement.BOTTOM_CENTER,
                suppressionKey = SIMULATION_GUIDE_HINT,
                condition = { hasActivities },
                style = PopupStyle.INFO
            )
        }
        onboardingManager.showPopup(config)
    }

    private val terminalPanel = CommandConsolePanel(workspace, this, history = savedCommandHistory)

    val bottomDockSplitter = SimbrainDesktopDock(
        mainComponent = sideDockSplitter,
        dockComponent = JTabbedPane().apply {
            addTab("Terminal", null, terminalPanel, "Simbrain command line")
            addTab("Components", null, ComponentPanel(this@SimbrainDesktop), "Show workspace components")
            addTab("Performance", null, PerformanceMonitorPanel(this@SimbrainDesktop.workspace), "Performance monitoring")
            addChangeListener {
                PerformanceMonitor.enabled = selectedComponent is PerformanceMonitorPanel
            }
        },
        orientation = JSplitPane.VERTICAL_SPLIT,
        defaultSize = WorkspacePreferences.bottomDockSize
    ).apply {
        addPropertyChangeListener(DIVIDER_LOCATION_PROPERTY) {
            if (dockComponent.isVisible) {
                WorkspacePreferences.bottomDockSize = dividerLocation
            }
        }
        // Show dock based on preference
        if (WorkspacePreferences.showBottomDockByDefault) {
            showDock()
        }
    }

    /** Show the Terminal tab and run [line] there, for commands that would close a Console window. */
    fun runInTerminal(line: String) = swingInvokeLater {
        bottomDockSplitter.showDock()
        (bottomDockSplitter.dockComponent as JTabbedPane).selectedComponent = terminalPanel
        terminalPanel.submit(line)
    }

    private val workspaceBounds: Rectangle

    val actionManager = WorkspaceActions()

    /**
     * Time indicator.
     */
    private val timeLabel = JLabel()

    /**
     * Update rate for display.
     */
    private var updateRate = 0

    /**
     * Timer to calculate update rate.
     */
    private var lastUpdateTimeMs: Long = 0

    /**
     * Timestep at the last update rate calculation.
     */
    private var lastTimestep = 0

    /**
     * Set while a quit is prompting, so a second quit request (e.g. one Cmd-Q reaching both the macOS quit
     * handler and the File menu key binding) does not open a second prompt.
     */
    private val quitInProgress = AtomicBoolean(false)

    private val mouseListener: MouseListener = object : MouseAdapter() {
        override fun mousePressed(mouseEvent: MouseEvent) {
            val lastClickedPoint = mouseEvent.point
            if (mouseEvent.isControlDown || mouseEvent.button == MouseEvent.BUTTON3) {
                contextMenu!!.show(
                    frame,
                    lastClickedPoint.getX().toInt() + MENU_X_OFFSET,
                    lastClickedPoint.getY().toInt() + MENU_Y_OFFSET
                )
            }
        }
    }

    private val windowListener: WindowListener = object : WindowAdapter() {
        override fun windowClosing(arg0: WindowEvent) {
            quit(false)
        }
    }

    /**
     * Listens to menu events for setting save enabled.
     */
    private val menuListener: MenuListener = object : MenuListener {
        override fun menuSelected(arg0: MenuEvent) {
            actionManager.saveWorkspaceAction.isEnabled = canSave()
        }

        override fun menuDeselected(arg0: MenuEvent) {
        }

        override fun menuCanceled(arg0: MenuEvent) {
        }
    }

    init {
        TypeOptionVisibility.exposedTypeNamesProvider = { workspace.exposedTypes }
        UnsavedChanges.onMark = { workspace.markChanged() }
        frame.iconImages = listOf(
            ResourceManager.getImage("simbrain_iconset/icon_20x20.png"),
            ResourceManager.getImage("simbrain_iconset/icon_32x32.png"),
            ResourceManager.getImage("simbrain_iconset/icon_40x40.png"),
            ResourceManager.getImage("simbrain_iconset/icon_64x64.png"),
            ResourceManager.getImage("simbrain_iconset/icon_128x128.png"),
            ResourceManager.getImage("simbrain_iconset/icon_512x512.png")
        )
        createAndAttachMenus()
        
        // Add macOS About and Quit menu handlers. With the screen menu bar, Cmd-Q belongs to the application
        // menu's Quit item rather than to the File menu action, so route it through quit() to get the save prompt.
        if (Utils.isMacOSX()) {
            Desktop.getDesktop().setAboutHandler {
                showAboutDialog()
            }
            Desktop.getDesktop().setQuitHandler { _, response ->
                // Answer AppKit right away and prompt afterwards; quit() exits the process unless the user cancels
                response.cancelQuit()
                SwingUtilities.invokeLater { quit(false) }
            }
        }
        
        wsToolBar = createToolBar()
        createContextMenu()
        val events = workspace.events
        events.workspaceCleared.on {
            workspaceComponentDesktopComponentMap.clear()
            desktopPane.removeAll()
            desktopPane.repaint()
            frame.title = FRAME_TITLE
            lastTimestep = 0
            updateTimeLabel()
        }
        // Surface the first failure of each coupling; the update loop keeps running the rest
        val warnedCouplings = mutableSetOf<Coupling>()
        workspace.couplingManager.events.couplingFailed.on(Dispatchers.Swing) { failure ->
            if (warnedCouplings.add(failure.coupling)) {
                showMessage(
                    "Coupling ${failure.coupling.description} failed to update and will keep failing " +
                            "silently until fixed:\n${failure.cause}",
                    MessageKind.WARNING,
                    title = "Coupling failed"
                )
            }
        }
        workspace.couplingManager.events.couplingRemoved.on { warnedCouplings.remove(it) }

        events.componentAdded.on(Dispatchers.Swing.immediate) {
            addDesktopComponent(it)
            onboardingManager.dismiss(WELCOME_HINT)
        }
        events.componentRemoved.on(Dispatchers.Swing) { wc  ->
            val component = workspaceComponentDesktopComponentMap.getImmediately(wc) as? DesktopComponent<*> ?: return@on
            workspaceComponentDesktopComponentMap.remove(wc)
            component.disposeView()
            component.parentFrame.dispose()
            if (!lastFocusedStack.isEmpty()) {
                lastFocusedStack.remove(component)
            }
            moveLastFocusedComponentToFront()
        }
        events.workspaceOpened.on(Dispatchers.Swing) {
            frame.title = workspace.currentFile!!.name
            lastTimestep = 0
            updateTimeLabel()
        }
        // Each iteration waits for the windows to draw it, unless the workspace runs as fast as possible: pending view
        // updates run now rather than at their next rate-capped turn, canvases turn the changes into repaint regions,
        // then the dirty regions paint, once
        workspace.displaySync = {
            withContext(Dispatchers.Swing) {
                UiWork.flushPending()
                frame.processPiccoloChanges()
                RepaintManager.currentManager(frame).paintDirtyRegions()
            }
        }
        // Sampled at frame rate: a fast run updates thousands of times a second, and a task per update would bury the EDT
        workspace.updater.events.workspaceUpdated.onUi(desktopUi, HIGH_RATE_GUI_REFRESH_INTERVAL_MS) { updateTimeLabel() }
        workspace.updater.events.runStarted.on { StandardDialog.setSimulationRunning(true) }
        workspace.updater.events.runFinished.on { StandardDialog.setSimulationRunning(false) }
        workspaceBounds = Rectangle(
            WORKSPACE_INSET,
            WORKSPACE_INSET,
            screenSize.width - WORKSPACE_INSET * 2,
            screenSize.height - WORKSPACE_INSET * 2
        )

        // Set up Desktop
        if (System.getProperty("os.name").lowercase(Locale.getDefault()).contains("windows")) {
            desktopPane.background = UIManager.getColor("Desktop.background")
            desktopPane.border = BorderFactory.createLoweredBevelBorder()
        }
        desktopPane.addMouseListener(mouseListener)
        desktopPane.preferredSize =
            Dimension(screenSize.width - WORKSPACE_INSET * 2, screenSize.height - WORKSPACE_INSET * 3)

        // Main panel
        val mainPanel = JPanel(BorderLayout()).apply {
            add(wsToolBar, BorderLayout.NORTH)
            add(bottomDockSplitter, BorderLayout.CENTER)
        }
        frame.contentPane = mainPanel

        // Configure frame
        frame.bounds = workspaceBounds
        frame.pack()
        frame.addWindowListener(windowListener)
        frame.isVisible = true

        // Set initial desktopPane bounds
        desktopPane.bounds = Rectangle(200, 0, frame.width - 200, frame.height)
        frame.isVisible = true

        // Set up Frame
        frame.bounds = workspaceBounds
        frame.contentPane = mainPanel
        frame.pack()
        frame.addWindowListener(windowListener)

        // Set the "dock" image.
        if (Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.ICON_IMAGE)) {
            Taskbar.getTaskbar().iconImage = ResourceManager.getImage("simbrain_iconset/icon_128x128.png")
        }

        // Make dragging a little faster but perhaps uglier.
        // desktop.setDragMode(JDesktopPane.OUTLINE_DRAG_MODE);
    }

    /**
     * Listener for swing component changes.
     */
    private val componentListener: ComponentListener = object : ComponentAdapter() {

        override fun componentMoved(event: ComponentEvent) {

            // Prevent window from being moved outside of visible area
            val x = event.component.bounds.getX().toInt()
            val y = event.component.bounds.getY().toInt()
            val width = event.component.bounds.getWidth().toInt()
            val height = event.component.bounds.getHeight().toInt()
            if (x < desktopPane.visibleRect.getX()) {
                event.component.setBounds(0, y, width, height)
            }
            if (y < desktopPane.visibleRect.getY()) {
                event.component.setBounds(x, 0, width, height)
            }

            workspace.markLayoutChanged()
        }

        override fun componentResized(arg0: ComponentEvent) {
            // System.out.println("Component resized");
            workspace.markLayoutChanged()
        }
    }

    /**
     * Takes the last gui component opened and moves it to the front of the simbrain desktop, place it in focus.
     */
    private fun moveLastFocusedComponentToFront() {
        if (!lastFocusedStack.isEmpty()) {
            val lastFocused = lastFocusedStack.peek()
            if (lastFocused != null) {
                try {
                    (lastFocused.parentFrame as JInternalFrame).isSelected = true
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun createToolBar(): JToolBar {
        val bar = JToolBar()
        bar.add(actionManager.openWorkspaceAction)
        bar.add(actionManager.saveWorkspaceAction)
        bar.addSeparator()
        bar.add(actionManager.iterateAction)
        bar.add(ToggleButton(actionManager.runControlActions).apply {
            setAction("Run")
            workspace.updater.events.runStarted.on {
                setAction("Stop")
            }
            workspace.updater.events.runFinished.on {
                setAction("Run")
            }
        })
        bar.addSeparator()
        bar.add(actionManager.openCouplingManagerAction)
        bar.addSeparator()
        bar.add(actionManager.newNetworkAction)

        bar.add(createDropdownButton(
            ResourceManager.getSmallIcon("menu_icons/World.png"),
            actionManager.newWorldActions,
            "Create a new world"
        ))

        bar.add(createDropdownButton(
            ResourceManager.getSmallIcon("menu_icons/BarChart.png"),
            actionManager.plotActions,
            "Create a new plot"
        ))

        bar.add(actionManager.newConsoleAction)

        // Toggle docks
        bar.addSeparator()
        bar.add(actionManager.toggleBottomDock)
        infoDockButton = bar.add(actionManager.toggleInfoDock)

        // Initialize time label
        timeLabel.border = BorderFactory.createEmptyBorder(0, 10, 0, 10)
        timeLabel.addMouseListener(object : MouseAdapter() {
            // Reset time if user double clicks on label.
            override fun mousePressed(event: MouseEvent) {
                if (event.clickCount == 2) {
                    workspace.resetTime()
                    lastTimestep = 0
                    updateTimeLabel()
                }
            }
        })
        updateTimeLabel()
        bar.add(timeLabel)
        return bar
    }

    /**
     * Create and attach workspace menus.
     */
    private fun createAndAttachMenus() {
        val menuBar = JMenuBar()
        menuBar.add(createFileMenu())
        menuBar.add(createViewMenu())
        menuBar.add(createInsertMenu())
        menuBar.add(createScriptMenu())
        menuBar.add(createHelpMenu())
        frame.jMenuBar = menuBar
    }

    private fun createScriptMenu(): JMenu {
        val scriptMenu = JMenu("Simulations")
        scriptMenu.addMenuListener(object : MenuListener {
            override fun menuSelected(e: MenuEvent) {
                scriptMenu.removeAll()
                simulations.addToMenu(scriptMenu) { sim -> openSimulation(sim) }
            }
            override fun menuDeselected(e: MenuEvent) {}
            override fun menuCanceled(e: MenuEvent) {}
        })
        return scriptMenu
    }

    /** Run [sim] in place of what is in the workspace, after offering to save unsaved changes. */
    private fun openSimulation(sim: NewSimulation) {
        workspace.launch {
            workspace.stop()
            if (confirmDiscardChanges()) {
                sim.run(this@SimbrainDesktop)
            }
        }
    }

    /** Ask whether to open the simulation with this name in the Simulations menu, for links in documentation. */
    fun openLinkedSimulation(name: String) {
        val sim = findSimulationByName(name)
        if (sim == null) {
            showMessage("There is no simulation named \"$name\".", MessageKind.WARNING, title = "Simulation not found")
        } else if (showConfirm(
                "It will replace what is in the workspace now.",
                okLabel = "Open",
                heading = "Open the simulation \"$name\"?",
                title = "Open simulation"
            )
        ) {
            openSimulation(sim)
        }
    }

    private fun createFileMenu(): JMenu {
        val fileMenu = JMenu("File")
        fileMenu.addMenuListener(menuListener)
        for (action in actionManager.openSaveWorkspaceActions) {
            fileMenu.add(action)
        }
        fileMenu.addSeparator()
        fileMenu.add(actionManager.clearWorkspaceAction)
        fileMenu.addSeparator()
        fileMenu.add(actionManager.showUpdaterDialog)
        fileMenu.addSeparator()
        fileMenu.add(JMenu("Preferences").apply {
            icon = ResourceManager.getSmallIcon("menu_icons/Prefs.png")
            add(actionManager.showWorkspacePreferencesAction)
            add(actionManager.showNetworkPreferencesAction)
            add(actionManager.showOdorWorldPreferencesAction)
            add(actionManager.showPlotPreferencesAction)
        })
        fileMenu.addSeparator()
        fileMenu.add(actionManager.resetHints)
        // On macOS, Quit (with its Cmd-Q shortcut) lives in the application menu; see the quit handler
        if (!Utils.isMacOSX()) {
            fileMenu.addSeparator()
            fileMenu.add(actionManager.quitWorkspaceAction)
        }
        return fileMenu
    }

    private fun createViewMenu(): JMenu {
        val viewMenu = JMenu("View")
        viewMenu.add(JMenuItem(actionManager.openCouplingManagerAction))
        viewMenu.addSeparator()
        viewMenu.add(JMenuItem(actionManager.toggleBottomDock))
        viewMenu.add(JMenuItem(actionManager.toggleInfoDock))
        viewMenu.addSeparator()
        viewMenu.add(JMenuItem(actionManager.resizeAllWindowsAction))
        viewMenu.add(JMenuItem(actionManager.repositionAllWindowsAction))
        viewMenu.addSeparator()
        viewMenu.add(JMenuItem(actionManager.showComponentBoundsAction))
        return viewMenu
    }

    /** The dark/light state currently realized in the Swing UI, to skip no-op re-themes. */
    private var appliedDark = WorkspacePreferences.themeMode.resolvedDark()

    /** Suppresses the macOS appearance event that applying a FlatLaf theme fires back at us. */
    private var applyingTheme = false

    /**
     * Sets the theme [mode] (persisting it) and applies it live if the resolved dark/light actually
     * changes. Used for programmatic switches; the Workspace Preferences dialog drives the same live
     * apply through [applyThemeIfChanged] on commit.
     */
    fun switchTheme(mode: ThemeMode) {
        WorkspacePreferences.themeMode = mode
        applyThemeIfChanged()
    }

    /**
     * Re-themes the live Swing UI when the resolved dark/light differs from what is realized:
     * re-installs the FlatLaf theme, repaints every open window (which also recolors SVG icons via
     * the live color filter), and re-themes the chrome Swing's own update cannot reach. Fired on a
     * Workspace Preferences commit and on a macOS OS-appearance change (for System mode). The native
     * window frame and macOS menu bar are set at launch (Splasher) and update only on restart.
     */
    private fun applyThemeIfChanged() {
        if (applyingTheme) return
        // Resolve synchronously so events that arrive together (a prefs commit and the macOS
        // appearance change it induces) apply in arrival order. A thread-per-event design let the
        // System-mode `defaults read` subprocesses finish out of order, so a stale read could revert
        // the theme. Only the Swing mutation is marshaled onto the EDT, where it belongs.
        val mode = WorkspacePreferences.themeMode
        val dark = mode.resolvedDark()
        if (dark == appliedDark) return
        SwingUtilities.invokeLater {
            if (dark == appliedDark) return@invokeLater
            appliedDark = dark
            applyingTheme = true
            try {
                setupLookAndFeel(mode)
                FlatLaf.updateUI()
                refreshThemedChrome()
            } finally {
                applyingTheme = false
            }
        }
    }

    /**
     * Re-applies theme-derived colors that [FlatLaf.updateUI] leaves stale because they are not
     * Swing UIResource values: the desktop background, table grid colors, and syntax and text world
     * styling are set explicitly. Views with a view scope (the network canvas, charts) subscribe to
     * [Theme.changed] themselves, which is fired at the end.
     */
    private fun refreshThemedChrome() {
        desktopPane.background = UIManager.getColor("Desktop.background")
        fun walk(c: Component) {
            when (c) {
                is JTable -> c.gridColor = Theme.divider
                is RSyntaxTextArea -> c.applyLafSyntaxTheme()
                is TextWorldPanel -> c.restyleDocument()
            }
            if (c is Container) c.components.forEach(::walk)
        }
        // Every visible table and text view is inside some window — the desktop frame (which holds the
        // internal frames) plus any dialogs/detached frames — so this reaches them all.
        Window.getWindows().forEach(::walk)
        Theme.changed.fireChanged()
    }

    private fun createInsertMenu(): JMenu {
        val insertMenu = JMenu("Insert")
        insertMenu.add(actionManager.newNetworkAction)
        // insertMenu.add(new OpenEditorAction(this)); //TODO: Move this action
        // manager
        val newGaugeSubMenu = JMenu("New plot")
        for (action in actionManager.plotActions) {
            newGaugeSubMenu.add(action)
        }
        insertMenu.add(newGaugeSubMenu)
        val newWorldSubMenu = JMenu("New world")
        for (action in actionManager.newWorldActions) {
            newWorldSubMenu.add(action)
        }
        insertMenu.add(newWorldSubMenu)
        insertMenu.addSeparator()
        insertMenu.add(actionManager.newDocViewerAction)
        insertMenu.add(actionManager.newConsoleAction)
        return insertMenu
    }

    private fun createHelpMenu(): JMenu {
        val helpMenu = JMenu("Help")
        helpMenu.add(ShowHelpAction("Documentation", "https://docs.simbrain.net/"))
        helpMenu.add(ShowHelpAction("Quick start", "https://docs.simbrain.net/docs/quickstart.html"))
        helpMenu.add(ShowHelpAction("Keyboard shortcuts", "https://docs.simbrain.net/docs/shortcuts.html"))
        helpMenu.addSeparator()
        helpMenu.add(actionManager.toggleInfoDock)
        helpMenu.addSeparator()
        helpMenu.add(ShowHelpAction("Credits", "https://simbrain.net/credits/"))
        
        // Add About menu item for non-macOS platforms (macOS has native About menu)
        if (!Utils.isMacOSX()) {
            helpMenu.addSeparator()
            val aboutAction = object : AbstractAction("About Simbrain") {
                override fun actionPerformed(e: ActionEvent) {
                    showAboutDialog()
                }
            }
            helpMenu.add(aboutAction)
        }
        
        return helpMenu
    }
    
    /**
     * Show the About dialog with version and build information
     */
    private fun showAboutDialog() {
        buildAboutDialog(frame).apply {
            isModal = true
            pack()
            setLocationRelativeTo(frame)
            isVisible = true
        }
    }

    private fun createContextMenu() {
        contextMenu = JPopupMenu()
        contextMenu!!.add(actionManager.newNetworkAction)
        val newGaugeSubMenu = JMenu("New plot")
        for (action in actionManager.plotActions) {
            newGaugeSubMenu.add(action)
        }
        contextMenu!!.add(newGaugeSubMenu)
        val newWorldSubMenu = JMenu("New world")
        for (action in actionManager.newWorldActions) {
            newWorldSubMenu.add(action)
        }
        contextMenu!!.add(newWorldSubMenu)
        contextMenu!!.addSeparator()
        contextMenu!!.add(actionManager.newDocViewerAction)
        contextMenu!!.add(actionManager.newConsoleAction)
    }


    /**
     * Returns the desktop component corresponding to a workspace component.
     */
    fun getDesktopComponentBlocking(component: WorkspaceComponent): DesktopComponent<*> {
        return runBlocking {
            workspaceComponentDesktopComponentMap.getImmediately(component)
                ?: throw IllegalStateException("Cannot find component ${component.name} in ${workspaceComponentDesktopComponentMap.keys.map { it.name }}")
        }
    }

    suspend fun getDesktopComponent(component: WorkspaceComponent): DesktopComponent<*> {
        return workspaceComponentDesktopComponentMap.get(component)
    }

    /**
     * Utility class for adding internal frames, which are not wrappers for WorkspaceComponents. Wraps GUI Component in
     * a JInternalFrame for Desktop.
     */
    private class DesktopInternalFrame(workspaceComponent: WorkspaceComponent) : GenericJInternalFrame() {
        /**
         * Reference to workspace component.
         */
        private val workspaceComponent: WorkspaceComponent

        /**
         * Gui Component.
         */
        private var desktopComponent: DesktopComponent<*>? = null

        /**
         * Construct an internal frame.
         */
        init {
            isResizable = true
            isMaximizable = true
            isIconifiable = true
            isClosable = true
            defaultCloseOperation = DO_NOTHING_ON_CLOSE
            addInternalFrameListener(WindowFrameListener())
            this.workspaceComponent = workspaceComponent
        }

        fun setGuiComponent(desktopComponent: DesktopComponent<*>?) {
            this.desktopComponent = desktopComponent
        }

        /**
         * Manage cleanup when a component is closed.
         */
        private inner class WindowFrameListener : InternalFrameAdapter() {
            override fun internalFrameActivated(e: InternalFrameEvent) {
                // TODO: Does not work properly. Should be used so that
                // the last focused stack tracks changes in focus and not just
                // open / close events.
                // lastFocusedStack.remove(guiComponent);
                // lastFocusedStack.push(guiComponent);
            }

            override fun internalFrameOpened(e: InternalFrameEvent) {
                super.internalFrameOpened(e)
            }

            override fun internalFrameClosing(e: InternalFrameEvent) {
                desktopComponent!!.close()
            }

            override fun internalFrameClosed(e: InternalFrameEvent) {
                super.internalFrameClosed(e)
            }
        }
    }

    fun addInternalFrame(internalFrame: JInternalFrame) {
        internalFrame.addInternalFrameListener(object : InternalFrameListener {
            override fun internalFrameActivated(arg0: InternalFrameEvent) {}
            override fun internalFrameClosed(arg0: InternalFrameEvent) {}
            override fun internalFrameClosing(arg0: InternalFrameEvent) {
                moveLastFocusedComponentToFront()
            }

            override fun internalFrameDeactivated(arg0: InternalFrameEvent) {}
            override fun internalFrameDeiconified(arg0: InternalFrameEvent) {
            }
            override fun internalFrameIconified(arg0: InternalFrameEvent) {
            }
            override fun internalFrameOpened(arg0: InternalFrameEvent) {
            }
        })
        desktopPane.add(internalFrame)
    }

    fun registerComponentInstance(
        workspaceComponent: WorkspaceComponent,
        desktopComponent: DesktopComponent<*>
    ) {
        workspaceComponentDesktopComponentMap[workspaceComponent] = desktopComponent
    }

    fun addDesktopComponent(workspaceComponent: WorkspaceComponent) {
        Logger.trace("Adding workspace component: $workspaceComponent")
        val componentFrame = DesktopInternalFrame(workspaceComponent)
        val desktopComponent = createDesktopComponent(componentFrame, workspaceComponent)
        componentFrame.setGuiComponent(desktopComponent)

        // Either add the window at a default location, or relative to the last
        // added window. Note that this is overridden when individual
        // components are opened
        if (workspaceComponentDesktopComponentMap.size == 0) {
            componentFrame.setBounds(
                DEFAULT_WINDOW_OFFSET,
                DEFAULT_WINDOW_OFFSET,
                desktopComponent.preferredSize.getWidth().toInt(),
                desktopComponent.preferredSize.getHeight().toInt()
            )
        } else {
            // This should be coordinated with the logic in
            // RepositionAllWindowsSction
            val highestComponentNumber = workspaceComponentDesktopComponentMap.size + 1
            val xMax = desktopPane.width - desktopComponent.preferredSize.getWidth()
            val yMax = desktopPane.height - desktopComponent.preferredSize.getHeight()
            componentFrame.setBounds(
                (highestComponentNumber * DEFAULT_WINDOW_OFFSET % xMax).toInt(),
                (highestComponentNumber * DEFAULT_WINDOW_OFFSET % yMax).toInt(),
                desktopComponent.preferredSize.getWidth().toInt(),
                desktopComponent.preferredSize.getHeight().toInt()
            )
        }

        // Other initialization
        componentFrame.addComponentListener(componentListener)
        componentFrame.contentPane = desktopComponent
        registerComponentInstance(workspaceComponent, desktopComponent)
        componentFrame.isVisible = true
        componentFrame.title = workspaceComponent.name
        desktopPane.add(componentFrame)
        lastFocusedStack.push(desktopComponent)
        desktopComponent.parentFrame.pack()
        // System.out.println(lastOpened.getName());

        // Forces last component of the desktop to the front
        try {
            (componentFrame as JInternalFrame).isSelected = true
        } catch (e: PropertyVetoException) {
            e.printStackTrace()
        }
    }

    /**
     * Shows the dialog for opening a workspace file.
     */
    suspend fun openWorkspace() {
        workspace.stop()
        if (!confirmDiscardChanges()) {
            return
        }
        val simulationChooser = SFileChooser(WorkspacePreferences.simulationDirectory, "Zip archive", "zip")
        val simFile = simulationChooser.showOpenDialog()
        if (simFile != null) {
            val progressWindow = ProgressWindow(100, "Loading workspace...")
            progressWindow.minimumSize = Dimension(300, 100)
            progressWindow.setLocationRelativeTo(null)
            progressWindow.isAlwaysOnTop = true

            try {
                workspace.openWorkspace(simFile, useDesktop = true) { current, total ->
                    swingInvokeLater {
                        progressWindow.progressBar.maximum = total
                        progressWindow.value = current
                        progressWindow.text = "Loading components: $current / $total"
                    }
                }
                WorkspacePreferences.simulationDirectory = simulationChooser.currentLocation!!
                workspace.currentFile = simFile
            } finally {
                // Close progress window when done
                progressWindow.close()
            }
        }
    }

    /**
     * Show a save-as dialog.
     */
    fun saveAs() {
        saveAs(checkForProblems = true)
    }

    /**
     * Show a save-as dialog.
     * @param checkForProblems whether to check for problematic save scenarios and show warning
     */
    private fun saveAs(checkForProblems: Boolean) {

        // Check if save would be problematic and show warning before file chooser
        if (checkForProblems && workspace.isSaveProblematic(this)) {
            if (!showSaveWarningDialog()) {
                return // User cancelled
            }
        }

        // Create the file chooser
        val chooser = SFileChooser(WorkspacePreferences.simulationDirectory, "Zip archive", "zip")

        // Set the file
        val theFile: File?
        theFile = if (workspace.currentFile != null) {
            chooser.showSaveDialog(workspace.currentFile)
        } else {
            // Default workspace
            chooser.showSaveDialog("workspace")
        }

        // Save the file by setting the current file
        if (theFile != null) {
            workspace.currentFile = theFile
            WorkspacePreferences.simulationDirectory = chooser.currentLocation!!
            save(theFile)
        }
    }

    /**
     * Whether Save would write anything: there are changes, or the workspace has never been written to a file.
     */
    private fun canSave() =
        workspace.changesExist() || (workspace.currentFile == null && workspace.componentList.isNotEmpty())

    /**
     * Save to the current file, or ask for one if the workspace has never been saved. Does nothing if [canSave] is
     * false.
     */
    fun save() {

        workspace.stop()

        if (canSave()) {
            // Check if save would be problematic and show warning
            if (workspace.isSaveProblematic(this)) {
                if (!showSaveWarningDialog()) {
                    return // User cancelled
                }
            }
            
            if (workspace.currentFile != null) {
                save(workspace.currentFile)
            } else {
                saveAs(checkForProblems = false) // Warning already shown above
            }
        }
    }

    /**
     * Save a specified file.
     *
     * @param file file to save.
     */
    private fun save(file: File?) {
        if (file != null) {
            frame.title = file.name
            workspace.save(file)
        }
    }

    /**
     * Show a warning dialog when saving a workspace with custom update actions or control panels
     * that won't be restored on reopen.
     *
     * @return true if user wants to proceed with save, false if cancelled
     */
    private fun showSaveWarningDialog(): Boolean {
        // Get the default dialog font
        val font = UIManager.getFont("Label.font")
        val fontFamily = font.family
        val fontSize = font.size
        
        val message = """
            <html>
            <body style='width: 400px; padding: 10px; font-family: $fontFamily; font-size: ${fontSize}pt;'>
            <p>This workspace contains custom update actions or control panels
            that will <b>NOT</b> be restored when reopening.</p>
            
            <p>To make this workspace reopenable, the simulation must:</p>
            <ul>
            <li>Have a unique simulationId (e.g., newSim("my_sim_id"))</li>
            <li>Register a reopen function with .registerReopenFunction()</li>
            </ul>
            
            <p>For more information, see:<br>
            <a href="https://docs.simbrain.net/docs/simulations/#saving-and-reopening-simulations">
            https://docs.simbrain.net/docs/simulations/#saving-and-reopening-simulations</a></p>
            
            <p>Do you want to save anyway?</p>
            </body>
            </html>
        """.trimIndent()
        
        // Create a JEditorPane to display HTML with clickable links
        val editorPane = JEditorPane("text/html", message).apply {
            isEditable = false
            isOpaque = false
            addHyperlinkListener { e ->
                if (e.eventType == HyperlinkEvent.EventType.ACTIVATED) {
                    try {
                        Desktop.getDesktop().browse(e.url.toURI())
                    } catch (ex: Exception) {
                        ex.printStackTrace()
                    }
                }
            }
        }
        
        val options = arrayOf("Yes", "No")
        val result = JOptionPane.showOptionDialog(
            frame,
            editorPane,
            "Warning: workspace may not reopen correctly",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null, // icon
            options, // button labels
            options[1] // initial value - "No" is the default
        )
        return result == 0 // 0 = Yes, 1 = No
    }

    /**
     * Clear desktop of all components. Show a save-as dialog if there have been changes.
     */
    suspend fun clearDesktop() {
        workspace.stop()
        if (confirmDiscardChanges()) {
            clearComponents()
        }
    }

    /**
     * If the workspace has unsaved changes, offer to save them before they are discarded.
     *
     * @return false if the user cancelled (including cancelling the save itself), in which case the workspace
     * should be left alone
     */
    private fun confirmDiscardChanges(): Boolean {
        if (workspace.componentList.isEmpty() || !workspace.hasUnsavedWork()) {
            return true
        }
        return when (showHasChangedDialog()) {
            0 -> {
                save()
                !workspace.hasUnsavedWork()
            }
            1 -> true
            else -> false
        }
    }

    /**
     * Helper method to clear all components from the desktop.
     */
    private suspend fun clearComponents() {
        onboardingManager.dismissAll()
        workspaceComponentDesktopComponentMap.clear()
        workspace.clearWorkspace()
    }

    /**
     * Create the GUI and show it. For thread safety, this method should be invoked from the event-dispatching thread.
     */
    private fun createAndShowGUI() {

        // Any time an exception occurs, present a dialog box with the error to the user
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val sw = StringWriter()
            e.printStackTrace(PrintWriter(sw))
            e.printStackTrace()
            val stackTrace = sw.toString()
            showText("An error occurred: ${e.message}\n\n$stackTrace", "Uncaught exception")
        }

        /*
         * Make sure we have nice window decorations.
         * JFrame.setDefaultLookAndFeelDecorated(true); Create and set up the
         * window.
         */
        frame.defaultCloseOperation = JFrame.DO_NOTHING_ON_CLOSE

        /** Open a default workspace  */
        // openWorkspace(workspace.getCurrentFile());

        frame.isVisible = true
        showWelcomeHint()
    }

    /**
     * Checks to see if anything has changed and then offers to save if true.
     *
     * @return the index of the button clicked (Save, Don't Save, Cancel), or null if the dialog was closed
     */
    private fun showHasChangedDialog(): Int? = showChoice(
        "Would you like to save these changes?",
        listOf("Save", "Don't save", "Cancel"),
        kind = MessageKind.WARNING,
        heading = "The workspace has changed since it was last saved",
        title = "Workspace has changed"
    )

    /**
     * Quit application.
     *
     * @param forceQuit should quit be forced.
     */
    fun quit(forceQuit: Boolean) {
        if (!quitInProgress.compareAndSet(false, true)) return
        try {
            if (forceQuit || confirmDiscardChanges()) {
                workspace.removeAllComponents()
                System.exit(0)
            }
        } finally {
            quitInProgress.set(false)
        }
    }

    fun updateTimeLabel() {
        val timestep = workspace.time
        val updateTimeMs = System.currentTimeMillis()
        if (updateTimeMs - lastUpdateTimeMs > 1000) {
            updateRate = timestep - lastTimestep
            lastTimestep = timestep
            lastUpdateTimeMs = updateTimeMs
        }
        val text = String.format("Timestep: %s (%sHz)", timestep, updateRate)
        timeLabel.text = text
    }

    /**
     * Returns the width of the visible portion of the desktop.
     */
    val width: Double
        get() = desktopPane.visibleRect.getWidth()

    /**
     * Returns the height of the visible portion of the desktop.
     */
    val height: Double
        get() = desktopPane.visibleRect.getHeight()

    /**
     * Position a component given an index. Lays out components in a pattern moving diagonally and downward across the
     * desktop.
     *
     * Note that this is overridden when individual components are opened.
     */
    fun positionComponent(
        positionIndex: Int,
        desktopComponent: DesktopComponent<*>
    ) {

        // TODO: Some better logic that detects whether some existing slot is
        // open would be nice, but this does well enough for now...
        if (positionIndex == 0) {
            // If this is the first window at it at a default position
            desktopComponent.parentFrame.setBounds(
                DEFAULT_WINDOW_OFFSET,
                DEFAULT_WINDOW_OFFSET,
                desktopComponent.preferredSize.getWidth().toInt(),
                desktopComponent.preferredSize.getHeight().toInt()
            )
        } else {
            // Add window below the current window at a slight offent
            desktopComponent.parentFrame.setBounds(
                ((positionIndex + 1) * DEFAULT_WINDOW_OFFSET
                        % (desktopPane.width - desktopComponent
                    .preferredSize.getWidth())).toInt(),
                ((positionIndex + 1) * DEFAULT_WINDOW_OFFSET
                        % (desktopPane.height - desktopComponent
                    .preferredSize.getHeight())).toInt(),
                desktopComponent.preferredSize.getWidth().toInt(),
                desktopComponent.preferredSize.getHeight().toInt()
            )
            // Focus the last positioned frame to have the focus
            try {
                (desktopComponent.parentFrame as JInternalFrame).isSelected = true
            } catch (e: PropertyVetoException) {
                e.printStackTrace()
            }
        }
    }

    /**
     * Reposition all the windows. Useful when windows get resized and can't be "recaptured".
     */
    suspend fun repositionAllWindows() {
        var i = 0
        for (frame in desktopPane.allFrames) {
            if (frame is JInternalFrame) {
                positionFrame(i++, frame)
            }
        }
    }

    private fun positionFrame(positionIndex: Int, frame: JInternalFrame) {
        if (positionIndex == 0) {
            frame.setBounds(
                DEFAULT_WINDOW_OFFSET,
                DEFAULT_WINDOW_OFFSET,
                frame.width,
                frame.height
            )
        } else {
            val xMax = desktopPane.width - frame.width
            val yMax = desktopPane.height - frame.height
            frame.setBounds(
                ((positionIndex + 1) * DEFAULT_WINDOW_OFFSET % xMax).toInt(),
                ((positionIndex + 1) * DEFAULT_WINDOW_OFFSET % yMax).toInt(),
                frame.width,
                frame.height
            )
            try {
                frame.isSelected = true
            } catch (e: PropertyVetoException) {
                e.printStackTrace()
            }
        }
    }

    fun resizeAllWindows() {
        var maxX = 0
        var maxY = 0
        val desktopHeight: Double = desktopPane.size.getHeight()
        val desktopWidth: Double = desktopPane.size.getWidth()

        for (c in desktopPane.components) {
            val bottomRightX = (c.width + c.x)
            val bottomRightY = (c.height + c.y)
            if (maxX < bottomRightX) {
                maxX = bottomRightX
            }
            if (maxY < bottomRightY) {
                maxY = bottomRightY
            }
        }

        val xScalingRatio = maxX / desktopWidth
        val yScalingRatio = maxY / desktopHeight

        val finalScalingRatio = if (xScalingRatio > yScalingRatio) 1 / xScalingRatio else 1 / yScalingRatio

        if (finalScalingRatio < 1) {
            for (c in desktopPane.components) {
                val orignalTopLeftX = c.x.toDouble()
                val orignalTopLeftY = c.y.toDouble()
                val originalWidth = c.width
                val originalHeight = c.height
                c.setBounds(
                    (orignalTopLeftX * finalScalingRatio).toInt(),
                    (orignalTopLeftY * finalScalingRatio).toInt(),
                    (originalWidth * finalScalingRatio).toInt(),
                    (originalHeight * finalScalingRatio).toInt()
                )
            }
        }
    }

    /**
     * Used by the component bounds action.
     */
    fun getComponentBoundsString() = desktopPane.allFrames.joinToString("\n") {
        "${it.title} (${it.x}, ${it.y}, ${it.width}, ${it.height})"
    }

    /**
     * Creates an instance of the proper wrapper class around the provided instance.
     */
    @JvmStatic
    fun createDesktopComponent(parentFrame: GenericFrame?, component: WorkspaceComponent): DesktopComponent<*> {
        val genericFrame = parentFrame ?: DesktopInternalFrame(component)
        return component.workspace.componentFactory.createGuiComponent(genericFrame, component)
    }

    /**
     * Simbrain main method. Creates a single instance of the Simulation class
     *
     * @param args currently not used
     */
    @JvmStatic
    fun main(args: Array<String>) {
        SwingUtilities.invokeLater { createAndShowGUI() }
    }
}

/**
 * Build the About dialog (logo, version/build info, website/credits links) on a [StandardDialog].
 */
fun buildAboutDialog(parent: Window?): StandardDialog {
    val logoImage = ResourceManager.getImage("simbrain_iconset/icon_128x128.png")

    val content = JPanel(MigLayout("wrap 1, insets 0", "[grow,center]")).apply {
        add(JLabel(ImageIcon(logoImage)))
        add(JLabel("Simbrain ${BuildInfo.versionName}").apply { font = Theme.font(18, Font.BOLD) }, "gaptop ${Theme.sectionGap}")
        add(JLabel(BuildInfo.fullVersionString).apply { font = Theme.font(14) }, "gaptop ${Theme.tightGap}")
        if (BuildInfo.buildNumber != "dev" && BuildInfo.commitSha != "unknown") {
            add(JLabel("Commit: ${BuildInfo.commitSha}").apply {
                font = Theme.font(12)
                foreground = Theme.mutedText
            }, "gaptop ${Theme.tightGap}")
        }
        add(JLabel("A framework for neural network simulation"), "gaptop ${Theme.sectionGap}")
    }

    return StandardDialog(parent, "About Simbrain").apply {
        contentPane = content
        addButton(JButton("Visit Simbrain website").apply {
            addActionListener { Utils.displayURLInBrowser("https://simbrain.net") }
        })
        addButton(JButton("View credits").apply {
            addActionListener { Utils.displayURLInBrowser("https://simbrain.net/credits/") }
        })
        setAsDoneDialog()
        isResizable = false
    }
}
