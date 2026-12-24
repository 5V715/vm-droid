package dev.silas.vmdroid.avf

import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/*
 * What Android offers beyond what the app always sets. The framework's classes don't exist in unit tests, so these
 * take what [Avf] read from them, or stand-ins.
 */

/** Names of methods and fields that could have something to do with how fast the VM runs. */
private val OF_INTEREST = Regex(
    "boost|uclamp|hugepage|cpu|balloon|affinity|priorit|perform|sched|latency|thread|power|idle|vcpu",
    RegexOption.IGNORE_CASE,
)

private const val OPTIONS_LINE_CHARACTERS = 900

/**
 * The Log's line about the builders' [methods], each as class, method name and parameter types, and the raw config's
 * [fields], each as class, field name and type.
 */
internal fun vmOptionsLine(
    methods: () -> List<Triple<String, String, List<String>>>, fields: () -> List<Triple<String, String, String>>,
): String {
    val found = runCatching(methods).map { all ->
        val offered = all.filter { (_, name) -> OF_INTEREST.containsMatchIn(name) }
            .map { (owner, name, parameters) -> "$owner.$name(${parameters.joinToString()})" }
        val raw = runCatching(fields)
        val set = raw.getOrDefault(emptyList()).filter { (_, name) -> OF_INTEREST.containsMatchIn(name) }
            .map { (owner, name, type) -> "$owner.$name:$type" }
        val problem = raw.exceptionOrNull()?.let { "Raw not readable (${it.javaClass.simpleName})" }
        ((offered + set).sorted() + listOfNotNull(problem)).joinToString().ifEmpty { "none of the kind looked for" }
    }.getOrElse { "not readable (${it.javaClass.simpleName})" }
    val line = "Android's VM options: $found"
    return if (line.length <= OPTIONS_LINE_CHARACTERS) line else line.take(OPTIONS_LINE_CHARACTERS - 1) + "…"
}

/**
 * A switch for how the VM is run that only some Android versions have, asked for by an experimental setting: a
 * [method] of `VirtualMachineConfig.Builder`, a [field] of the raw config which Android makes of the builder's and
 * hands to its service, and the [flag] that crosvm then gets. The rest are the words of the Log's lines.
 */
internal enum class VmSwitch(
    val method: String,
    val field: String,
    val flag: String,
    val subject: String,
    val asked: String,
    val refused: String,
    val switch: String,
) {
    CPU_PRIORITY(
        "setShouldBoostUclamp", "boostUclamp", "--boost-uclamp",
        "Linux's CPUs", "priority", "the priority", "priority switch",
    ),
    HUGE_PAGES(
        "setShouldUseHugepages", "hugePages", "--hugepages",
        "Linux's memory", "huge pages", "huge pages", "huge-pages switch",
    ),
}

/** What the Log says when a start with huge pages on fails before Linux is up. */
internal const val HUGE_PAGES_FAILED =
    "Linux's memory: the start failed with huge pages on — turn the setting off if this repeats"

/** The builder's method for [switch], or null. */
internal fun switchMethod(switch: VmSwitch, builder: Class<*>): Method? = builder.methods.firstOrNull {
    it.name == switch.method && it.parameterTypes.singleOrNull() == Boolean::class.javaPrimitiveType
}

/** The raw config's field for [switch], or null. */
internal fun rawSwitchField(switch: VmSwitch, type: Class<*>): Field? = type.fields.firstOrNull {
    it.name == switch.field && it.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
}

/** Turns on each switch that is [asked] for and that the config's [builder] has, and returns what came of it. */
internal fun askBuilder(builder: Any, asked: (VmSwitch) -> Boolean): Map<VmSwitch, Result<Unit>> =
    VmSwitch.entries.filter(asked).mapNotNull { switch ->
        switchMethod(switch, builder.javaClass)?.let { switch to runCatching<Unit> { it.invoke(builder, true) } }
    }.toMap()

/**
 * What the Log says about [switch], if it is [asked] for. [ask] sets the raw config's field, and is null if there is
 * none. [builder] is what came of the builder's method, and null if there is none. The raw config is what reaches the
 * VM, so its field counts first. A builder that refused is said too, when the raw config's field was set.
 */
internal fun switchLines(switch: VmSwitch, asked: Boolean, builder: Result<Unit>?, ask: (() -> Unit)?): List<String> {
    if (!asked) return emptyList()
    val subject = switch.subject
    val raw = ask?.let { runCatching(it) }
    val done = raw ?: builder ?: return listOf("$subject: this Android has no ${switch.switch}")
    val line = done.fold({ "$subject: ${switch.asked} asked for" }) {
        "$subject: Android refused ${switch.refused} (${describe(it)})"
    }
    val builderRefusal = builder?.exceptionOrNull()?.takeIf { raw?.isSuccess == true }
    return listOfNotNull(line, builderRefusal?.let { "$subject: the builder refused (${describe(it)})" })
}

/** The class of an exception and the first line of its message. */
private fun describe(thrown: Throwable): String {
    // Reflection wraps what a called method threw.
    val cause = (thrown as? InvocationTargetException)?.targetException ?: thrown
    val message = cause.message?.lineSequence()?.firstOrNull()?.let { ": $it" }.orEmpty()
    return "${cause.javaClass.simpleName}$message"
}

/** Sets [switch] in the [raw] config, if it is [asked] for. Never throws: the VM starts with or without it. */
internal fun askRawConfig(raw: Any, switch: VmSwitch, asked: Boolean, builder: Result<Unit>?, log: (String) -> Unit) {
    runCatching {
        val ask: (() -> Unit)? = runCatching { rawSwitchField(switch, raw.javaClass) }.fold(
            { field -> field?.let { { it.setBoolean(raw, true) } } },
            { thrown -> { throw thrown } },
        )
        switchLines(switch, asked, builder, ask).forEach(log)
    }
}

/**
 * The VM's manager logs what it starts crosvm with, after the path of the module that says it. It may log what Linux
 * prints under its own tag too, so nothing else may come before these words.
 */
private val CROSVM_ARGUMENTS =
    Regex("""^[VDIWEF] [^:]*virtmgr[^:]*: (?:\w+(?:::\w+)*: )?Running crosvm with args:""")

/** Whether [line], one of [dev.silas.vmdroid.vm.SystemLog]'s, says what crosvm was started with. */
internal fun isCrosvmArguments(line: String): Boolean = CROSVM_ARGUMENTS.containsMatchIn(line)

/**
 * What the VM's system log [lines] say about whether crosvm got [switch], or null if they don't say. A long line is
 * cut, and the flag may come late in it, so only a complete list can lack it.
 */
internal fun passedOnLine(switch: VmSwitch, lines: List<String>): String? {
    val arguments = lines.lastOrNull(::isCrosvmArguments) ?: return null
    // The flag as an element of its own in the list, which is in Rust's debug format: `["run", "--flag"]`.
    val flag = Regex("""(?:\[|, )"${switch.flag}(?:"|=)""")
    return "${switch.subject}: " + when {
        flag.containsMatchIn(arguments) -> "Android passed ${switch.refused} on"
        arguments.endsWith("\"]") -> "Android did not pass ${switch.refused} on"
        else -> "could not tell whether Android passed ${switch.refused} on"
    }
}
