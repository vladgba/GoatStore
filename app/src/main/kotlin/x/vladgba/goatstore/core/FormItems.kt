package x.vladgba.goatstore.core

/**
 * Declarative form model, ported from Obtainium's GeneratedForm. Sources describe
 * their per-app and per-source settings with these items; the UI renders them
 * generically (see ui/GeneratedForm.kt).
 */
sealed class FormItem(open val key: String, open val label: String) {
    abstract fun defaultValue(): Any?

    /** Hides the item depending on the other values of the form; null means always visible. */
    var visibleWhen: ((Map<String, Any?>) -> Boolean)? = null
    /** Makes a text field mandatory depending on the other values of the form. */
    var requiredWhen: ((Map<String, Any?>) -> Boolean)? = null
    /** Explanation shown below the item (an English source string), or null. */
    var subtitle: ((Map<String, Any?>) -> String?)? = null
    /** Replaces [label] depending on the other values of the form. */
    var labelWhen: ((Map<String, Any?>) -> String)? = null
    /** The default is only shown in forms and is not written to new apps. */
    var omitDefault = false

    fun isVisible(values: Map<String, Any?>) = visibleWhen?.invoke(values) ?: true
    fun isRequired(values: Map<String, Any?>) = (this is FormText && required) || requiredWhen?.invoke(values) == true
}

data class FormText(
    override val key: String,
    override val label: String,
    val value: String = "",
    val required: Boolean = false,
    val hint: String? = null,
    val password: Boolean = false,
    val multiline: Boolean = false,
    val isRegex: Boolean = false,
) : FormItem(key, label) {
    override fun defaultValue(): Any = value
}

data class FormSwitch(
    override val key: String,
    override val label: String,
    val value: Boolean = false,
    val disabled: Boolean = false,
) : FormItem(key, label) {
    override fun defaultValue(): Any = value
}

/** Dropdown; options are value to label. Also used for Obtainium's slider. */
data class FormDropdown(
    override val key: String,
    override val label: String,
    val options: List<Pair<String, String>>,
    val value: String = options.firstOrNull()?.first ?: "",
) : FormItem(key, label) {
    override fun defaultValue(): Any = value
}

data class FormHeader(override val label: String) : FormItem("", label) {
    override fun defaultValue(): Any? = null
}

/**
 * Repeatable group of fields. The value is a list of maps (one per row, keyed by
 * the sub-item keys), exactly how Obtainium's GeneratedFormSubForm stores it.
 */
data class FormSubForm(
    override val key: String,
    override val label: String,
    val items: List<FormItem>,
    val value: List<Map<String, Any?>> = emptyList(),
) : FormItem(key, label) {
    override fun defaultValue(): Any = value
    fun newRow(): Map<String, Any?> = items.defaultValues()
}

/** Normalizes a stored subform value (maps or JSONObjects) into rows. */
fun subFormRows(raw: Any?): List<Map<String, Any?>> = (raw as? List<*>).orEmpty().mapNotNull { e ->
    when (e) {
        is Map<*, *> -> e.entries.associate { it.key.toString() to it.value }
        is org.json.JSONObject -> jsonToMap(e)
        else -> null
    }
}

fun List<FormItem>.defaultValues(): Map<String, Any?> =
    filter { it !is FormHeader && !it.omitDefault }.associate { it.key to it.defaultValue() }

fun regexError(value: String): String? {
    if (value.isEmpty()) return null
    return runCatching { Regex(value); null }.getOrElse { "Invalid regular expression" }
}

fun validateForm(items: List<FormItem>, values: Map<String, Any?>): String? {
    for (item in items) {
        if (!item.isVisible(values)) continue
        if (item is FormText) {
            val v = values[item.key]?.toString().orEmpty()
            if (item.isRequired(values) && v.isBlank()) return "${item.label} is required"
            if (item.isRegex) regexError(v)?.let { return "${item.label}: $it" }
        } else if (item is FormSubForm) {
            for (row in subFormRows(values[item.key])) validateForm(item.items, row)?.let { return it }
        }
    }
    return null
}
