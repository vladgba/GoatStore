package x.vladgba.goatstore.core

/**
 * Declarative form model, ported from Obtainium's GeneratedForm. Sources describe
 * their per-app and per-source settings with these items; the UI renders them
 * generically (see ui/GeneratedForm.kt).
 */
sealed class FormItem(open val key: String, open val label: String) {
    abstract fun defaultValue(): Any?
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
    filter { it !is FormHeader }.associate { it.key to it.defaultValue() }

fun regexError(value: String): String? {
    if (value.isEmpty()) return null
    return runCatching { Regex(value); null }.getOrElse { "Invalid regular expression" }
}

fun validateForm(items: List<FormItem>, values: Map<String, Any?>): String? {
    for (item in items) {
        if (item is FormText) {
            val v = values[item.key]?.toString().orEmpty()
            if (item.required && v.isBlank()) return "${item.label} is required"
            if (item.isRegex) regexError(v)?.let { return "${item.label}: $it" }
        } else if (item is FormSubForm) {
            for (row in subFormRows(values[item.key])) validateForm(item.items, row)?.let { return it }
        }
    }
    return null
}
