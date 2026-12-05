package org.simbrain.util.propertyeditor

/**
 * A value of an editable property that can be written as one word of text, for where a setting is typed rather than
 * chosen in a dialog, as at the command line. What [toString] returns is that text, and [fromText] reads it back.
 */
interface TextValue {

    /**
     * The value that [text] describes, of the same kind as this one.
     *
     * @throws IllegalArgumentException if the text does not describe one, with a message that can be shown to the
     * user
     */
    fun fromText(text: String): TextValue
}
