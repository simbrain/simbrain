/**
 * The [GuiEditable] property delegate and the widgets the annotated property editor builds from it. Widgets
 * own their own Swing components and commit values back through the delegate; [ObjectWidget] additionally
 * offers a type dropdown, whose entries are filtered through [TypeOptionVisibility] so that
 * [HiddenTypeOption] types appear only when the workspace exposes them or they are already in use.
 */
package org.simbrain.util.propertyeditor

import org.simbrain.util.*
import org.simbrain.util.SimbrainConstants.NULL_STRING
import org.simbrain.util.table.*
import org.simbrain.util.widgets.ChoicesWithNull
import org.simbrain.util.widgets.ColorSelector
import org.simbrain.util.widgets.ThemeColorSelector
import org.simbrain.util.widgets.YesNoNull
import org.simbrain.workspace.WorkspacePreferences
import smile.math.matrix.Matrix
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.ActionEvent
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.io.File
import java.text.DecimalFormat
import java.text.NumberFormat
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.table.TableCellRenderer
import javax.swing.text.DefaultFormatterFactory
import javax.swing.text.NumberFormatter
import kotlin.math.min
import kotlin.reflect.*
import kotlin.reflect.full.functions
import kotlin.reflect.jvm.javaField
import kotlin.reflect.jvm.jvmErasure

/**
 * A special kind of value that can be parsed by an [AnnotatedPropertyEditor].
 *
 * Examples which illustrates how this works can be found in [APETestObjectKotlin].
 *
 * The [onUpdate] function can be used to set the state of the parameter when the property editor changes state. When
 * doing this, the values of other editor components can be queried using [UpdateFunctionContext.widgetValue].
 *
 * Can only be used in Kotlin. In java use the [UserParameter] annotation. [UserParameter] must also be used when custom
 * getter/setter functions are used.
 *
 * @param O the type of the base object that holds the parameter
 * @param T the type of the value of this property
 */
class GuiEditable<O : EditableObject, T>(
    initValue: T,
    label: String? = null,
    val description: String? = null,
    val min: T? = null,
    val max: T? = null,
    val increment: T? = null,
    val order: Int = 0,
    val displayOnly: Boolean = false,
    val showDetails: Boolean = true,
    val useLegacySetter: Boolean = false,
    val tab: String? = null,
    val conditionallyEnabledBy: KMutableProperty1<O, Boolean>? = null,
    val conditionallyDisabledBy: KMutableProperty1<O, Boolean>? = null,
    val conditionallyVisibleBy: KMutableProperty1<O, Boolean>? = null,
    val conditionallyHiddenBy: KMutableProperty1<O, Boolean>? = null,
    val useCheckboxFrom: KMutableProperty1<O, Boolean>? = null,
    val typeMapProvider: KFunction<List<Class<out EditableObject>>>? = null,
    val columnMode: Boolean = false,
    val showLabeledBorder: Boolean = true,
    val getter: (GuiEditableGetterContext<O, T>.() -> T)? = null,
    val setter: (GuiEditableSetterContext<O, T>.(T) -> Unit)? = null,
    val useFileChooser: Boolean = false,
    val fileChooserInitialDirectory: String? = null,
    val tensorDescriptor: KProperty1<O, TensorDescriptor>? = null,
    val multiline: Boolean = false,
    val textAreaRows: Int = 5,
    val textAreaColumns: Int = 32,
    private val onUpdate: (UpdateFunctionContext<O, T>).() -> Unit = { }
) {

    var value: T = initValue

    private var _baseObject: O? = null
    val baseObject: O
        get() {
            if (_baseObject == null) throw IllegalStateException("Base object not initialized")
            return _baseObject!!
        }

    @Transient
    private var _property: KProperty1<O, T>? = null
    val property: KProperty1<O, T>
        get() {
            if (_property == null) throw IllegalStateException("Property not initialized")
            return _property!!
        }

    private var _label: String? = label
    val label: String
        get() {
            if (_label == null) throw IllegalStateException("Label not initialized")
            return _label!!
        }

    operator fun getValue(baseObject: O, property: KProperty<*>): T {
        initInternalValues(baseObject, property)
        return getter?.invoke(GuiEditableGetterContext(this)) ?: value
    }

    @JvmName("getValueNoArgs")
    fun getValue(): T = getValue(baseObject, property)

    @JvmName("setValueNoArgs")
    fun setValue(value: T) = setValue(baseObject, property, value)

    operator fun setValue(
        baseObject: O,
        property: KProperty<*>,
        value: T
    ) {
        initInternalValues(baseObject, property)
        if (setter != null) {
            setter.invoke(GuiEditableSetterContext(this), value)
        } else {
            this.value = value
        }
    }

    private fun initInternalValues(
        baseObject: O,
        property: KProperty<*>,
    ) {
        if (_baseObject == null) {
            _baseObject = baseObject
        }
        if (_property == null) {
            if (!displayOnly && property !is KMutableProperty<*>) {
                throw IllegalArgumentException("Property $property is not mutable")
            }
            _property = property as KProperty1<O, T>
        }
        if (_label == null) {
            _label = property.name.convertCamelCaseToSpaces()
        }
    }

    fun update(context: UpdateFunctionContext<O, T>) {
        with(context) {
            // conditionallyEnabledBy: enable when true
            if (conditionallyEnabledBy?.isWidget() == false) {
                enableWidget(conditionallyEnabledBy.getter.call(baseObject))
            }
            if (updateEventProperty == conditionallyEnabledBy) {
                enableWidget(widgetValue(conditionallyEnabledBy))
            }
            // conditionallyDisabledBy: disable when true (inverse of enabled)
            if (conditionallyDisabledBy?.isWidget() == false) {
                enableWidget(!conditionallyDisabledBy.getter.call(baseObject))
            }
            if (updateEventProperty == conditionallyDisabledBy) {
                enableWidget(!widgetValue(conditionallyDisabledBy))
            }
            // conditionallyVisibleBy: show when true
            if (conditionallyVisibleBy?.isWidget() == false) {
                showWidget(conditionallyVisibleBy.getter.call(baseObject))
            }
            if (updateEventProperty == conditionallyVisibleBy) {
                showWidget(widgetValue(conditionallyVisibleBy))
            }
            // conditionallyHiddenBy: hide when true (inverse of visible)
            if (conditionallyHiddenBy?.isWidget() == false) {
                showWidget(!conditionallyHiddenBy.getter.call(baseObject))
            }
            if (updateEventProperty == conditionallyHiddenBy) {
                showWidget(!widgetValue(conditionallyHiddenBy))
            }
        }
        if (context.monitoringPropertyNames == null || context.updateEventProperty.name in context.monitoringPropertyNames!!) {
            onUpdate(context)
        }
    }

}

class GuiEditableGetterContext<O : EditableObject, T>(private val guiEditable: GuiEditable<O, T>) {
    val field get() = guiEditable.value
}

class GuiEditableSetterContext<O : EditableObject, T>(private val guiEditable: GuiEditable<O, T>) {
    val baseObject get() = guiEditable.baseObject
    var field get() = guiEditable.value
        set(newValue) {
            guiEditable.value = newValue
        }
}

/**
 * Converts [UserParameter] annotation to [GuiEditable].
 */
fun <O : EditableObject> UserParameter.toGuiEditable(obj: O, property: KProperty1<out Any, *>): GuiEditable<O, Any?> {

    fun Any?.toParameterDataType(): Any? {
        val thisNumber = this as Double
        if (thisNumber.isNaN()) return null
        val type = property.returnType.classifier as KClass<*>
        return when (type) {
            Int::class -> (thisNumber).toInt()
            Long::class -> (thisNumber).toLong()
            Float::class -> (thisNumber).toFloat()
            Double::class -> this
            else -> this
        }
    }

    fun loadInitValue(): Any? {
        return try {
            property.getter.call(obj)
        } catch (e: java.lang.IllegalStateException) {
            throw IllegalStateException(
                "Could not access property ${property.javaField?.declaringClass?.kotlin?.simpleName}::${property.name}",
                e
            )
        } catch (e: Exception) {
            throw IllegalStateException(
                "Something went wrong when accessing ${property.javaField?.declaringClass?.kotlin?.simpleName}::${property.name}: [${e::class.simpleName}] ${e.message}",
                e
            )
        }
    }

    return GuiEditable(
        initValue = loadInitValue(),
        label = label,
        description = description.ifEmpty { null },
        min = minimumValue.toParameterDataType(),
        max = maximumValue.toParameterDataType(),
        increment = increment.toParameterDataType(),
        order = order,
        displayOnly = displayOnly,
        showDetails = showDetails,
        useLegacySetter = useLegacySetter,
        columnMode = columnMode,
        useFileChooser = useFileChooser,
        multiline = multiline,
        textAreaRows = textAreaRows,
        textAreaColumns = textAreaColumns,
        fileChooserInitialDirectory = fileChooserInitialDirectory.ifEmpty { null },
        tab = tab,
        typeMapProvider = if (typeMapProvider.isNotEmpty()) {
            property.returnType
                .jvmErasure.functions
                .first { it.name == typeMapProvider } as KFunction<List<Class<out CopyableObject>>>
        } else {
           null
       },
        onUpdate = {
        }
    )
}

/**
 * Provides a context for the update function.
 * O and T must match O and T of the parent user parameter.
 */
class UpdateFunctionContext<O : EditableObject, T>(
    private val editor: AnnotatedPropertyEditor<O>,
    private val parameter: GuiEditable<O, T>,
    val updateEventProperty: KProperty<*>,
    private val enableWidgetProvider: (Boolean) -> Unit,
    private val widgetVisibilityProvider: (Boolean) -> Unit,
    private val refreshSourceProvider: (T) -> Unit = {},
) {

    /**
     * For any property names in this set, if any of them changed, the update function will be called.
     */
    var monitoringPropertyNames: HashSet<String>? = null

    fun initializeOrGetMonitoringPropertyNames(): HashSet<String> {
        if (monitoringPropertyNames == null) {
            monitoringPropertyNames = HashSet()
        }
        return monitoringPropertyNames!!
    }

    /**
     * Provides the value of a widget that can be used inside the update function.
     * Example: `widgetValue(Neuron::activation)` returns the current value of the text field used to edit activation
     * (NOT the actual activation of the model neuron).
     *
     * Note: Since widgetValue is also used to register [monitoringPropertyNames], it must not be hidden behind a conditional
     */
    fun <WT> widgetValue(property: KMutableProperty1<O, WT>): WT {
        initializeOrGetMonitoringPropertyNames().add(property.name)
        return property.withTempPublicAccess {
            editor.propertyNameWidgetMap[property.name]?.value as? WT
                ?: throw IllegalArgumentException("Property $property is not a user parameter")
        }
    }

    /**
     * See [widgetValue].
     * Provides a simpler way to access to property.
     * Example: `widgetValue(::activation)` in Neuron
     */
    fun <WT> widgetValue(property: KMutableProperty0<WT>): WT {
        initializeOrGetMonitoringPropertyNames().add(property.name)
        return property.withTempPublicAccess {
            editor.propertyNameWidgetMap[property.name]?.value as? WT
                ?: throw IllegalArgumentException("Property $property is not a user parameter")
        }
    }

    fun KProperty<*>.isWidget(): Boolean {
        return editor.propertyNameWidgetMap.containsKey(name)
    }

    val thisValue: T get() = parameter.value

    fun enableWidget(enabled: Boolean) {
        enableWidgetProvider(enabled)
    }

    fun showWidget(visible: Boolean) {
        widgetVisibilityProvider(visible)
        editor.parameterJLabels[parameter]?.isVisible = visible
    }

    fun refreshValue(newValue: T) {
        refreshSourceProvider(newValue)
    }
}

/**
 * Events to fire when the property dialog changes. Changing boolean values, editing text, etc. will fire this event.
 * Allows some dialog entries to respond to others.
 */
class ParameterEvents<O : EditableObject, T> : FlowEvents() {

    val valueChanged = OneArgEvent<KProperty1<O, T>>()

}

sealed class ParameterWidget<O : EditableObject, T>(val parameter: GuiEditable<O, T>, var isConsistent: Boolean) {

    val events = ParameterEvents<O, T>()

    abstract val widget: JComponent

    val component by lazy {
        if (parameter.useCheckboxFrom != null) {
            JPanel().also {
                it.layout = BoxLayout(it, BoxLayout.X_AXIS)
                it.add(enablingCheckbox)
                it.add(widget)
            }
        } else {
            widget
        }
    }

    /**
     * True if the widget should take up extra room when its editor is made larger, rather than staying at its
     * preferred size.
     */
    open val growsWithEditor: Boolean get() = false

    abstract val value: T

    /**
     * The value to write to [editingObject] on commit. Widgets that can hold a partially edited value merge their
     * edits into the object's current value; every other widget writes [value].
     */
    open fun valueFor(editingObject: O): T = value

    abstract fun refresh(property: KProperty<*>)

    private val enablingCheckbox by lazy {
        if (parameter.useCheckboxFrom != null) {
            JCheckBox().also {
                it.isSelected = parameter.useCheckboxFrom.get(parameter.baseObject)
                widget.isEnabled = it.isSelected
                it.addActionListener { _ ->
                    parameter.useCheckboxFrom.set(parameter.baseObject, it.isSelected)
                    widget.isEnabled = it.isSelected
                }
            }
        } else {
            null
        }
    }

}

class EnumWidget<O : EditableObject, T : Enum<*>>(
    val editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, T>,
    isConsistent: Boolean
) : ParameterWidget<O, T>(parameter, isConsistent) {

    override val widget by lazy {

        val clazz = parameter.property.returnType
        val method = clazz.jvmErasure.functions.find { it.name == "values" }
        val enumValues = method!!.call()
        ChoicesWithNull(enumValues as Array<T>).also {
            if (!isConsistent) {
                it.setNull()
            } else {
                it.selectedItem = parameter.value
            }
            it.addActionListener { _ ->
                events.valueChanged.fire(parameter.property)
                this@EnumWidget.isConsistent = true
                it.removeNull()
            }
        }
    }

    override var value: T
        get() = widget.selectedItem as T
        set(value) {
            // Not used
        }

    override fun refresh(property: KProperty<*>) {
        parameter.update(UpdateFunctionContext(
            editor,
            parameter,
            property,
            enableWidgetProvider = { enabled ->
                widget.isEnabled = enabled
            },
            widgetVisibilityProvider = { visible ->
                widget.isVisible = visible
            }
        ))
    }
}

class BooleanWidget<O : EditableObject>(
    val editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, Boolean>,
    isConsistent: Boolean
) : ParameterWidget<O, Boolean>(parameter, isConsistent) {

    override val widget by lazy {
        YesNoNull().also {
            it.isSelected = parameter.value
            if (!isConsistent) {
                it.setNull()
            }
        }.also {
            it.addActionListener { _ ->
                events.valueChanged.fire(parameter.property)
                this@BooleanWidget.isConsistent = true
                it.removeNull()
            }
        }
    }

    override val value: Boolean
        get() = widget.isSelected

    override fun refresh(property: KProperty<*>) {
        parameter.update(UpdateFunctionContext(
            editor,
            parameter,
            property,
            enableWidgetProvider = { enabled ->
                widget.isEnabled = enabled
            },
            widgetVisibilityProvider = { visible ->
                widget.isVisible = visible
            }
        ))
    }
}

class NumericWidget<O : EditableObject, T>(
    val editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, T>,
    isConsistent: Boolean
) : ParameterWidget<O, T>(parameter, isConsistent) {

    val type = parameter.property.returnType.classifier as KClass<*>

    private fun cast(value: Any): T {
        return when (type) {
            Int::class -> (value as Number).toInt() as T
            Short::class -> (value as Number).toShort() as T
            Long::class -> (value as Number).toLong() as T
            Float::class -> (value as Number).toFloat() as T
            Double::class -> (value as Number).toDouble() as T
            else -> throw IllegalArgumentException("Unsupported type $type")
        }
    }

    override val widget by lazy {
        val defaultStepSize = when (type) {
            Int::class, Short::class, Long::class -> 1
            Float::class, Double::class -> 0.1
            else -> throw IllegalArgumentException("Unsupported type $type")
        }

        val step = cast(parameter.increment ?: defaultStepSize)

        val model = when (type) {
            Int::class -> CustomSpinnerNumberModel(
                parameter.value as Int,
                parameter.min as Int?,
                parameter.max as Int?,
                step as Int
            )

            Short::class -> CustomSpinnerNumberModel(
                parameter.value as Short,
                parameter.min as Short?,
                parameter.max as Short?,
                step as Short
            )

            Long::class -> CustomSpinnerNumberModel(
                parameter.value as Long,
                parameter.min as Long?,
                parameter.max as Long?,
                step as Long
            )

            Float::class -> CustomSpinnerNumberModel(
                parameter.value as Float,
                parameter.min as Float?,
                parameter.max as Float?,
                step as Float
            )

            Double::class -> CustomSpinnerNumberModel(
                parameter.value as Double,
                parameter.min as Double?,
                parameter.max as Double?,
                step as Double
            )

            else -> throw IllegalArgumentException("Unsupported type $type")
        }
        JSpinner(model).also {
            val format = if (type == Int::class || type == Long::class || type == Short::class) {
                NumberFormat.getIntegerInstance(it.getLocale())
            } else {
                NumberFormat.getNumberInstance(it.getLocale()).apply { maximumFractionDigits = 12 }
            } as DecimalFormat
            val formatterEditor = NumberFormatter(format)
            formatterEditor.minimum = parameter.min as Comparable<T>?
            formatterEditor.maximum = parameter.max as Comparable<T>?
            formatterEditor.valueClass = type.javaObjectType
            val factory = DefaultFormatterFactory(formatterEditor)
            val ftf: JFormattedTextField = (it.editor as JSpinner.DefaultEditor).textField
            ftf.setFocusLostBehavior(JFormattedTextField.PERSIST)
            ftf.columns = 10
            ftf.isEditable = true
            ftf.setFormatterFactory(factory)
            (it.editor as JSpinner.DefaultEditor).textField?.text = if (!isConsistent) {
                NULL_STRING
            } else {
                parameter.value.toString()
            }
            ftf.addFocusListener(object : FocusAdapter() {
                val defaultBorder = ftf.border
                override fun focusLost(e: FocusEvent) {
                    super.focusLost(e)
                    if (ftf.isEditValid) {
                        ftf.border = defaultBorder
                        ftf.commitEdit()
                    } else {
                        ftf.border = BorderFactory.createLineBorder(Theme.errorText)
                    }
                }

                override fun focusGained(e: FocusEvent?) {
                    super.focusGained(e)
                    ftf.border = defaultBorder
                }
            })
        }.also {
            it.addChangeListener {
                events.valueChanged.fire(parameter.property)
                this@NumericWidget.isConsistent = true
            }
        }
    }

    override val value: T
        get() = widget.value as T

    override fun refresh(property: KProperty<*>) {
        parameter.update(UpdateFunctionContext(
            editor,
            parameter,
            property,
            enableWidgetProvider = { enabled ->
                widget.isEnabled = enabled
            },
            widgetVisibilityProvider = { visible ->
                widget.isVisible = visible
            }
        ))
    }

    class CustomSpinnerNumberModel<T>(number: T, minimum: T?, maximum: T?, stepSize: T) : SpinnerNumberModel(number.coerceIn(minimum, maximum), minimum, maximum, stepSize) where T : Number, T : Comparable<T>{
        override fun getNextValue(): T {
            return incrValue(1)
        }

        override fun getPreviousValue(): T {
            return incrValue(-1)
        }

        private fun incrValue(dir: Int): T {
            val newValue = (value as Number).toDouble() + dir * stepSize.toDouble()

            maximum?.let {
                if (newValue > (it as Number).toDouble()) {
                    @Suppress("UNCHECKED_CAST")
                    return it as T
                }
            }

            minimum?.let {
                if (newValue < (it as Number).toDouble()) {
                    @Suppress("UNCHECKED_CAST")
                    return it as T
                }
            }

            @Suppress("UNCHECKED_CAST")
            return when (stepSize) {
                is Int -> newValue.toInt()
                is Short -> newValue.toInt().toShort()
                is Long -> newValue.toLong()
                is Float -> newValue.toFloat()
                is Double -> newValue
                else -> newValue
            } as T
        }
    }

}

class DisplayOnlyWidget<O : EditableObject, T>(
    val editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, T>,
    isConsistent: Boolean
) : ParameterWidget<O, T>(parameter, isConsistent) {

    override val widget by lazy {
        JLabel().also {
            it.text = if (this.isConsistent) parameter.value.toString() else NULL_STRING
        }
    }

    override val value: T
        get() = parameter.value

    override fun refresh(property: KProperty<*>) {
        parameter.update(UpdateFunctionContext(
            editor,
            parameter,
            property,
            enableWidgetProvider = {},
            widgetVisibilityProvider = { visible ->
                widget.isVisible = visible
            }
        ))
    }
}

class StringWidget<O : EditableObject>(
    val editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, String?>,
    isConsistent: Boolean
) : ParameterWidget<O, String?>(parameter, isConsistent) {

    private var changed = false

    val textField by lazy {
        JTextField().also {
            it.text = if (this@StringWidget.isConsistent) parameter.value else NULL_STRING
            it.columns = 20
        }.also {
            it.document.addDocumentListener(object : DocumentListener {
                fun update() {
                    events.valueChanged.fire(parameter.property)
                    this@StringWidget.isConsistent = true
                    changed = true
                }

                override fun insertUpdate(e: DocumentEvent) {
                    update()
                }

                override fun removeUpdate(e: DocumentEvent?) {
                    update()
                }

                override fun changedUpdate(e: DocumentEvent?) {
                    update()
                }
            })
        }
    }

    private val fileChooserButtonDelegation = lazy {
        JButton("...").also {
            it.addActionListener { e: ActionEvent ->
                val dir = parameter.value?.let { parameterValue ->
                    File(parameterValue).let { file ->
                        if (file.exists()) {
                            if (file.isDirectory) file else file.parentFile
                        } else {
                            null
                        }
                    }?.absolutePath
                } ?: parameter.fileChooserInitialDirectory ?: WorkspacePreferences.simulationDirectory
                SFileChooser(dir, description = "Open...").showOpenDialog()?.let { file ->
                    textField.text = file.absolutePath
                    changed = true
                }
            }
        }
    }

    val fileChooserButton by fileChooserButtonDelegation

    override val widget by lazy {
        JPanel().also {
            it.layout = BoxLayout(it, BoxLayout.X_AXIS)
            it.add(textField)
            if (parameter.useFileChooser) {
                it.add(fileChooserButton)
            }
        }
    }

    override val value: String?
        get() = if (changed) textField.text else parameter.value

    override fun refresh(property: KProperty<*>) {
        parameter.update(UpdateFunctionContext(
            editor,
            parameter,
            property,
            enableWidgetProvider = { enabled ->
                textField.isEnabled = enabled
                if (fileChooserButtonDelegation.isInitialized()) {
                    fileChooserButton.isEnabled = enabled
                }
            },
            widgetVisibilityProvider = { visible ->
                widget.isVisible = visible
            }
        ))
    }
}

class ColorWidget<O : EditableObject>(
    val editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, Color>,
    isConsistent: Boolean
) : ParameterWidget<O, Color>(parameter, isConsistent) {

    override val widget by lazy {
        ColorSelector().also {
            if (isConsistent) {
                it.value = parameter.value
            } else {
                it.setNull()
            }
            it.addChangeListener { _ ->
                this@ColorWidget.isConsistent = true
                events.valueChanged.fire(parameter.property)
            }
        }
    }

    override val value: Color
        get() = widget.value

    override fun refresh(property: KProperty<*>) {
        parameter.update(UpdateFunctionContext(
            editor,
            parameter,
            property,
            enableWidgetProvider = { enabled ->
                widget.isEnabled = enabled
            },
            widgetVisibilityProvider = { visible ->
                widget.isVisible = visible
            }
        ))
    }
}

class ThemeColorWidget<O : EditableObject>(
    val editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, ThemeColor>,
    isConsistent: Boolean
) : ParameterWidget<O, ThemeColor>(parameter, isConsistent) {

    override val widget by lazy {
        ThemeColorSelector().also {
            if (isConsistent) {
                it.value = parameter.value
            } else {
                it.setNull()
            }
            it.onChanged = {
                this@ThemeColorWidget.isConsistent = true
                events.valueChanged.fire(parameter.property)
            }
        }
    }

    override val value: ThemeColor
        get() = widget.value

    override fun refresh(property: KProperty<*>) {
        parameter.update(UpdateFunctionContext(
            editor,
            parameter,
            property,
            enableWidgetProvider = { enabled ->
                widget.isEnabled = enabled
            },
            widgetVisibilityProvider = { visible ->
                widget.isVisible = visible
            }
        ))
    }
}

/**
 * Base for widgets that edit a value through a table. When the edited objects hold different values, the table
 * shows "..." in each cell where they differ and the shared value everywhere else. Editing any cell marks the
 * widget consistent; on commit each object receives the table's cells where they hold a value and keeps its own
 * where they still show "...". When the values have different shapes a "..." label stands in for the table, since
 * one table cannot be written to all of them.
 */
abstract class TableParameterWidget<O : EditableObject, T>(
    val editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, T>,
    isConsistent: Boolean
) : ParameterWidget<O, T>(parameter, isConsistent) {

    protected abstract fun createTablePanel(): JComponent

    protected abstract fun shapeOf(value: T): List<Int>

    /**
     * The table's cells written over [base]. Cells still showing "..." keep the value from [base].
     */
    protected abstract fun mergeInto(base: T): T

    val tablePanel: JComponent by lazy { createTablePanel() }

    /**
     * True when every edited object's value has the same shape, so one table can be written to all of them.
     */
    val canEditInconsistentValues: Boolean by lazy {
        editor.editingObjects.map { shapeOf(it) }.distinct().size == 1
    }

    protected open fun shapeOf(editingObject: O): List<Int> = shapeOf(parameter.property.get(editingObject))

    /**
     * The values the table is seeded from: every object's value when they differ but share a shape, otherwise
     * just the first object's.
     */
    protected val seedValues: List<T> by lazy {
        if (isConsistent || !canEditInconsistentValues) {
            listOf(parameter.value)
        } else {
            editor.editingObjects.map { parameter.property.get(it) }
        }
    }

    /**
     * Seed cells for a table given each seed value laid out as a row-major grid: the value all objects share at a
     * cell, or null where they differ.
     */
    protected fun seedCells(grids: List<List<List<Any?>>>): MutableList<MutableList<Any?>> {
        val first = grids.first()
        return first.indices.map { row ->
            first[row].indices.map { col ->
                val cells = grids.map { it[row][col] }
                cells.first().takeIf { shared -> cells.all { it == shared } }
            }.toMutableList()
        }.toMutableList()
    }

    protected fun columnsOf(count: Int, type: Column.DataType) =
        MutableList(count) { Column("Column ${it + 1}", type) }

    /**
     * Allows the "..." cells to be edited and marks the widget consistent on the first edit, so that the table is
     * committed.
     */
    protected fun <M : SimbrainDataFrame> M.trackingEdits(): M = apply {
        allowNullEditing = true
        addTableModelListener {
            if (!this@TableParameterWidget.isConsistent) {
                this@TableParameterWidget.isConsistent = true
                this@TableParameterWidget.events.valueChanged.fire(parameter.property)
            }
        }
    }

    /**
     * Cells of a table holding a vector, read along the column or the row depending on [GuiEditable.columnMode].
     */
    protected fun vectorCells(model: SimbrainDataFrame): List<Any?> = if (parameter.columnMode) {
        (0 until model.rowCount).map { model.getValueAt(it, 0) }
    } else {
        (0 until model.columnCount).map { model.getValueAt(0, it) }
    }

    protected fun vectorGrid(cells: List<Any?>): List<List<Any?>> = if (parameter.columnMode) {
        cells.map { listOf(it) }
    } else {
        listOf(cells)
    }

    override val value: T
        get() = mergeInto(parameter.value)

    override fun valueFor(editingObject: O): T = mergeInto(parameter.property.get(editingObject))

    private val placeholderPanel: JComponent by lazy {
        JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
            add(JLabel(NULL_STRING).apply {
                toolTipText = "Selected objects have different shapes, so this data cannot be edited together."
            })
        }
    }

    override val widget: JComponent by lazy {
        JPanel(BorderLayout()).apply {
            add(if (canEditInconsistentValues) tablePanel else placeholderPanel)
        }
    }

    override fun refresh(property: KProperty<*>) {
        parameter.update(UpdateFunctionContext(
            editor,
            parameter,
            property,
            enableWidgetProvider = { enabled ->
                widget.isEnabled = enabled
            },
            widgetVisibilityProvider = { visible ->
                widget.isVisible = visible
            }
        ))
    }

    /**
     * Renders cells whose values differ across the edited objects as "...".
     */
    protected fun showPlaceholderForNullCells(table: JTable) {
        val delegate = table.getDefaultRenderer(Any::class.java)
        table.setDefaultRenderer(Any::class.java, TableCellRenderer { t, cellValue, isSelected, hasFocus, row, column ->
            // The default renderer keeps an explicitly set foreground for later cells, so set it before delegating
            // and let the renderer resolve it for every cell.
            (delegate as? JComponent)?.foreground = if (cellValue == null) Theme.mutedText else null
            delegate.getTableCellRendererComponent(t, cellValue, isSelected, hasFocus, row, column).also {
                if (cellValue == null && it is JLabel) {
                    it.text = NULL_STRING
                }
            }
        })
    }

    protected fun createHeaderlessTablePanel(model: SimbrainDataFrame): JComponent = JPanel().apply {
        layout = BorderLayout()
        SimbrainTablePanel(
            model, useDefaultToolbarAndMenu = false, useRowHeaders = false,
            usePadding = false
        ).also {
            it.table.tableHeader = null
            showPlaceholderForNullCells(it.table)
            add(it)
            minimumSize = Dimension(200, min((model.rowCount + 1) * 17 + 2, 100))
            preferredSize = Dimension(200, min((model.rowCount + 1) * 17 + 2, 100))
        }
    }
}

class DoubleArrayWidget<O : EditableObject>(
    editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, DoubleArray>,
    isConsistent: Boolean
) : TableParameterWidget<O, DoubleArray>(editor, parameter, isConsistent) {

    val model = BasicDataFrame(
        seedCells(seedValues.map { vectorGrid(it.toList()) }),
        columns = columnsOf(if (parameter.columnMode) 1 else parameter.value.size, Column.DataType.DoubleType)
    ).trackingEdits()

    override fun createTablePanel() = createHeaderlessTablePanel(model)

    override fun shapeOf(value: DoubleArray) = listOf(value.size)

    override fun mergeInto(base: DoubleArray): DoubleArray {
        val cells = vectorCells(model)
        return DoubleArray(cells.size) { (cells[it] as? Number)?.toDouble() ?: base.getOrElse(it) { 0.0 } }
    }
}

class TensorWidget<O : EditableObject>(
    editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, DoubleArray>,
    isConsistent: Boolean,
    private val descriptor: TensorDescriptor
) : TableParameterWidget<O, DoubleArray>(editor, parameter, isConsistent) {

    override val growsWithEditor get() = true

    /** One BasicDataFrame per slice (tab). */
    val sliceModels: List<BasicDataFrame> = (0 until descriptor.numSlices).map { sliceIdx ->
        BasicDataFrame(
            seedCells(seedValues.map { value -> descriptor.extractSlice(value, sliceIdx).map { row -> row.toList() } }),
            columns = columnsOf(descriptor.numCols, Column.DataType.DoubleType)
        ).trackingEdits()
    }

    private fun createTensorTablePanel(model: BasicDataFrame) = SimbrainTablePanel(
        model,
        useDefaultToolbarAndMenu = false,
        useRowHeaders = false,
        usePadding = false
    ).apply {
        showPlaceholderForNullCells(table)
        addAction(table.fillAction)
        addAction(table.zeroFillAction)
        addAction(table.randomizeAction)
        addAction(table.editRandomizerAction)
        addSeparator()
        addAction(table.createShowEigenValuesAction())
        addAction(table.showBoxPlotAction)
        addAction(table.createShowMatrixPlotAction())
    }

    override fun createTablePanel(): JComponent {
        // header ~25px, each data row ~20px, plus border/insets ~6px, cap at 300
        val tableHeight = min(50 + descriptor.numRows * 20 + 6, 300)
        val tableWidth = min(descriptor.numCols * 55 + 30, 500).coerceAtLeast(200)

        if (descriptor.numSlices == 1) {
            // Single slice: no tabs needed
            return object : JPanel(BorderLayout()) {
                init {
                    createTensorTablePanel(sliceModels[0]).also { add(it) }
                }
                override fun getPreferredSize() = Dimension(tableWidth, tableHeight)
                override fun getMinimumSize() = preferredSize
            }
        }

        // Multiple tab axes → nested tab panes; single tab axis → flat tabs
        val tabDepth = descriptor.tabAxes.size
        val totalTabOverhead = tabDepth * 35

        fun buildTablePanel(sliceIdx: Int) = JPanel(BorderLayout()).apply {
            createTensorTablePanel(sliceModels[sliceIdx]).also { add(it) }
        }

        /**
         * Recursively build nested JTabbedPanes.
         * [tabAxisLevel] is the index into descriptor.tabAxes we're nesting at.
         * [baseSlice] is the accumulated slice offset from outer tab selections.
         * [sliceStride] is how many slices each tab at this level spans.
         */
        fun buildTabs(tabAxisLevel: Int, baseSlice: Int, sliceStride: Int): JComponent {
            val axis = descriptor.tabAxes[tabAxisLevel]
            val axisSize = descriptor.dimensions[axis]
            val tabbedPane = JTabbedPane()
            val childStride = sliceStride / axisSize

            for (i in 0 until axisSize) {
                val childBase = baseSlice + i * childStride
                val label = descriptor.axisLabel(tabAxisLevel, i)
                if (tabAxisLevel == tabDepth - 1) {
                    // Leaf level: add table directly
                    tabbedPane.addTab(label, buildTablePanel(childBase))
                } else {
                    // Intermediate level: recurse
                    tabbedPane.addTab(label, buildTabs(tabAxisLevel + 1, childBase, childStride))
                }
            }
            return tabbedPane
        }

        return object : JPanel(BorderLayout()) {
            init {
                add(buildTabs(0, 0, descriptor.numSlices))
            }
            override fun getPreferredSize() = Dimension(tableWidth, tableHeight + totalTabOverhead)
            override fun getMinimumSize() = preferredSize
        }
    }

    override fun shapeOf(value: DoubleArray) = listOf(value.size)

    /**
     * Tensors of equal length can still be laid out differently, so compare the descriptor's dimensions.
     */
    override fun shapeOf(editingObject: O): List<Int> =
        parameter.tensorDescriptor!!.get(editingObject).dimensions.toList()

    override fun mergeInto(base: DoubleArray): DoubleArray {
        val result = base.copyOf()
        for (sliceIdx in 0 until descriptor.numSlices) {
            val slice = descriptor.extractSlice(base, sliceIdx)
            val model = sliceModels[sliceIdx]
            for (row in 0 until model.rowCount) {
                for (col in 0 until model.columnCount) {
                    (model.getValueAt(row, col) as? Number)?.let { slice[row][col] = it.toDouble() }
                }
            }
            descriptor.writeSlice(result, sliceIdx, slice)
        }
        return result
    }
}

class IntArrayWidget<O : EditableObject>(
    editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, IntArray>,
    isConsistent: Boolean
) : TableParameterWidget<O, IntArray>(editor, parameter, isConsistent) {

    val model = BasicDataFrame(
        seedCells(seedValues.map { vectorGrid(it.toList()) }),
        columns = columnsOf(if (parameter.columnMode) 1 else parameter.value.size, Column.DataType.IntType)
    ).trackingEdits()

    override fun createTablePanel() = createHeaderlessTablePanel(model)

    override fun shapeOf(value: IntArray) = listOf(value.size)

    override fun mergeInto(base: IntArray): IntArray {
        val cells = vectorCells(model)
        return IntArray(cells.size) { (cells[it] as? Number)?.toInt() ?: base.getOrElse(it) { 0 } }
    }
}

class BooleanArrayWidget<O : EditableObject>(
    editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, BooleanArray>,
    isConsistent: Boolean
) : TableParameterWidget<O, BooleanArray>(editor, parameter, isConsistent) {

    val model = BasicDataFrame(
        seedCells(seedValues.map { value -> vectorGrid(value.map { if (it) 1 else 0 }) }),
        columns = columnsOf(if (parameter.columnMode) 1 else parameter.value.size, Column.DataType.IntType)
    ).trackingEdits()

    override fun createTablePanel() = createHeaderlessTablePanel(model)

    override fun shapeOf(value: BooleanArray) = listOf(value.size)

    override fun mergeInto(base: BooleanArray): BooleanArray {
        val cells = vectorCells(model)
        return BooleanArray(cells.size) { (cells[it] as? Number)?.let { n -> n.toInt() != 0 } ?: base.getOrElse(it) { false } }
    }
}

class StringArrayWidget<O : EditableObject>(
    editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, Array<String>>,
    isConsistent: Boolean
) : TableParameterWidget<O, Array<String>>(editor, parameter, isConsistent) {

    val model = BasicDataFrame(
        seedCells(seedValues.map { vectorGrid(it.toList()) }),
        columns = columnsOf(if (parameter.columnMode) 1 else parameter.value.size, Column.DataType.StringType)
    ).trackingEdits()

    override fun createTablePanel() = createHeaderlessTablePanel(model)

    override fun shapeOf(value: Array<String>) = listOf(value.size)

    override fun mergeInto(base: Array<String>): Array<String> {
        val cells = vectorCells(model)
        return Array(cells.size) { cells[it]?.toString() ?: base.getOrElse(it) { "" } }
    }
}

class MatrixWidget<O : EditableObject>(
    editor: AnnotatedPropertyEditor<O>,
    parameter: GuiEditable<O, Matrix>,
    isConsistent: Boolean
) : TableParameterWidget<O, Matrix>(editor, parameter, isConsistent) {

    /**
     * Vectors are shown as a row unless [GuiEditable.columnMode] asks for a column vector to stay a column.
     * Matrices with more than one row and column are shown as they are.
     */
    private val transposeForDisplay = parameter.value.let {
        !(it.nrow() > 1 && it.ncol() > 1) && !(parameter.columnMode && it.ncol() == 1)
    }

    private fun displayed(value: Matrix) = if (transposeForDisplay) value.transpose() else value

    val model = BasicDataFrame(
        seedCells(seedValues.map { displayed(it).toArray().map { row -> row.toList() } }),
        columns = columnsOf(displayed(parameter.value).ncol(), Column.DataType.DoubleType)
    ).trackingEdits()

    override fun createTablePanel() = createHeaderlessTablePanel(model)

    override fun shapeOf(value: Matrix) = listOf(value.nrow(), value.ncol())

    override fun mergeInto(base: Matrix): Matrix {
        val displayedBase = displayed(base)
        val result = Matrix(model.rowCount, model.columnCount)
        for (row in 0 until model.rowCount) {
            for (col in 0 until model.columnCount) {
                result[row, col] = (model.getValueAt(row, col) as? Number)?.toDouble()
                    ?: if (row < displayedBase.nrow() && col < displayedBase.ncol()) displayedBase[row, col] else 0.0
            }
        }
        return if (transposeForDisplay) result.transpose() else result
    }
}

/**
 * Produce property editor for an object “inside” a larger property editor, displayed in a collapsable panel with a
 * dropdown.  Assumes there is a [GuiEditable.typeMapProvider] that allows the type of the object to be specified.
 *
 * An example is [NeuronUpdateRule].
 *
 * If all the fields of an object are singletons, then the widget is displayed using a simpler “enum” style,
 * without a collapsable panel.
 */
class ObjectWidget<O : EditableObject, T : EditableObject>(
    private val editor: AnnotatedPropertyEditor<O>,
    private val objectList: List<T>,
    parameter: GuiEditable<O, T>,
    isConsistent: Boolean
) : ParameterWidget<O, T>(parameter, isConsistent) {

    private var _prototypeObject: T? = null

    override val value: T
        get() = _prototypeObject ?: objectList.first()

    /**
     * If all the fields of an object are singletons, then the widget is displayed using a simpler “enum” style,
     * without a collapsable panel.
     */
    val useEnumStyle by lazy {
        typeMap?.values?.all { it.objectInstance != null } == true
    }

    /**
     * Finds first superclass with a getTypes method, and if one is found a dropdown is provided that allows the
     * object’s type to be edited. Otherwise, simply embed the object with its own APE.
     */
    private fun getTypeMap(parameter: GuiEditable<O, T>): Map<String, KClass<*>>? {
        val candidates: List<KClass<*>> = if (parameter.typeMapProvider != null) {
            when (parameter.typeMapProvider.parameters.size) {
                0 -> parameter.typeMapProvider.call()
                1 -> parameter.typeMapProvider.call(value)
                else -> throw IllegalStateException("Only no-arg functions or member functions of the value type (${value::class.simpleName}) are supported")
            }.map { it.kotlin }
        } else {
            (parameter.value)::class.sealedClassSiblings()
                ?: (parameter.value as? CopyableObject)?.getTypeList()?.map { it.kotlin }
                ?: return null
        }
        val typesInUse = objectList.map { it::class }
        return candidates
            .filter { TypeOptionVisibility.isVisible(it, typesInUse) }
            .associateBy { it.displayName }
    }

    private val typeMap = getTypeMap(parameter)

    /**
     * Display names of the types currently offered in the dropdown, in dropdown order.
     */
    val typeOptions: List<String> get() = typeMap?.keys?.toList() ?: emptyList()

    private val editorPanelContainer = JPanel()

    lateinit var objectTypeEditor: AnnotatedPropertyEditor<T>
        private set

    /**
     * if null, then the object type is not editable
     */
    private val dropDown: JComboBox<String>? = typeMap?.run {
        JComboBox<String>().apply {
            typeMap.keys.forEach {
                addItem(it)
            }
            selectedItem = value::class.displayName
            addActionListener { e: ActionEvent? ->

                // Create the prototype object and refresh editor panel
                try {
                    typeMap[selectedItem as String]?.let {  clazz ->
                        val prototypeObject = if (clazz.objectInstance != null) {
                            clazz.objectInstance
                        } else {
                            clazz.callNoArgConstructor()
                        } as T
                        _prototypeObject = prototypeObject
                        objectTypeEditor = AnnotatedPropertyEditor(listOf(prototypeObject))
                        editorPanelContainer.removeAll()
                        editorPanelContainer.add(objectTypeEditor)
                        this@ObjectWidget.isConsistent = true
                        removeItem(NULL_STRING)
                        revalidate()
                        events.valueChanged.fire(parameter.property)
                        SwingUtilities.getWindowAncestor(this)?.pack()
                    }
                } catch (exception: Exception) {
                    println("Failed to create prototype object for $parameter with type $selectedItem and class ${typeMap[selectedItem as String]}")
                    exception.printStackTrace()
                }
            }
        }.apply {
            if (!isConsistent) {
                addItem(NULL_STRING)
                setSelectedIndex(itemCount - 1)
            }
        }
    }

    override val widget: JComponent by lazy {
        if (useEnumStyle) {
            dropDown ?: JPanel().apply { isVisible = false }
        } else {
            JPanel(BorderLayout()).apply {
                if (parameter.showLabeledBorder) {
                    border = Theme.sectionBorder(parameter.label)
                    toolTipText = parameter.description
                }
                val detailTrianglePanel = DetailTrianglePanel(
                    editorPanelContainer,
                    defaultOpen = parameter.showDetails,
                    topPanelComponent = dropDown
                )
                add(detailTrianglePanel, BorderLayout.CENTER)
                if (isConsistent) {
                    objectTypeEditor = AnnotatedPropertyEditor(objectList)
                    editorPanelContainer.add(objectTypeEditor)
                    if (dropDown == null && objectTypeEditor.parameterWidgetMap.isEmpty()) {
                        isVisible = false
                    }
                }
            }
        }
    }

    override fun refresh(property: KProperty<*>) {
        parameter.update(UpdateFunctionContext(
            editor,
            parameter,
            property,
            enableWidgetProvider = { enabled ->
                widget.isEnabled = enabled
            },
            widgetVisibilityProvider = { visible ->
                widget.isVisible = visible
            },
            refreshSourceProvider = { newValue ->
                _prototypeObject = newValue
                objectTypeEditor = AnnotatedPropertyEditor(listOf(newValue))
                editorPanelContainer.removeAll()
                editorPanelContainer.add(objectTypeEditor)
                if (objectTypeEditor.parameterWidgetMap.isEmpty()) {
                    widget.isVisible = false
                } else {
                    widget.isVisible = true
                }
                SwingUtilities.getWindowAncestor(editorPanelContainer)?.pack()
            }
        ))
    }

}

@Target(AnnotationTarget.CLASS)
annotation class APETabOder(vararg val tabs: String)

/**
 * Marks a type that stays out of type dropdowns (see [ObjectWidget]) unless the current workspace exposes it
 * or an object being edited already uses it. Use it for types that only make sense inside a particular
 * simulation, which exposes them with `exposeTypes` in its `newSim` body.
 */
@Target(AnnotationTarget.CLASS)
annotation class HiddenTypeOption

/**
 * Decides whether a [HiddenTypeOption] type appears in a type dropdown. The desktop installs
 * [exposedTypeNamesProvider] so the decision follows the open workspace; without a desktop only types
 * already in use are shown.
 */
object TypeOptionVisibility {

    var exposedTypeNamesProvider: () -> Set<String> = { emptySet() }

    fun isVisible(type: KClass<*>, typesInUse: Collection<KClass<*>>): Boolean {
        if (!type.java.isAnnotationPresent(HiddenTypeOption::class.java)) return true
        return type in typesInUse || type.qualifiedName in exposedTypeNamesProvider()
    }
}
