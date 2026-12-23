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

/** Android's switch for the priority of the VM's CPUs, on `VirtualMachineConfig.Builder`, or null. */
internal fun cpuPriorityMethod(builder: Class<*>): Method? = builder.methods.firstOrNull {
    it.name == "setShouldBoostUclamp" && it.parameterTypes.singleOrNull() == Boolean::class.javaPrimitiveType
}

/** The same switch in the raw config, which Android makes of the builder's and hands to its service, or null. */
internal fun rawPriorityField(type: Class<*>): Field? = type.fields.firstOrNull {
    it.name == "boostUclamp" && it.type == Boolean::class.javaPrimitiveType && !Modifier.isStatic(it.modifiers)
}

/**
 * What the Log says about the priority, if it is [asked] for. [ask] sets the raw config's switch, and is null if there
 * is none. [builder] is what came of the builder's method, and null if there is none. The raw config is what reaches
 * the VM, so its switch counts first. A builder that refused is said too, when the raw config's switch was set.
 */
internal fun cpuPriorityLines(asked: Boolean, builder: Result<Unit>?, ask: (() -> Unit)?): List<String> {
    if (!asked) return emptyList()
    val raw = ask?.let { runCatching(it) }
    val done = raw ?: builder ?: return listOf("Linux's CPUs: this Android has no priority switch")
    val line = done.fold({ "Linux's CPUs: priority asked for" }) { "Linux's CPUs: Android refused the priority (${describe(it)})" }
    val builderRefusal = builder?.exceptionOrNull()?.takeIf { raw?.isSuccess == true }
    return listOfNotNull(line, builderRefusal?.let { "Linux's CPUs: the builder refused (${describe(it)})" })
}

/** The class of an exception and the first line of its message. */
private fun describe(thrown: Throwable): String {
    // Reflection wraps what a called method threw.
    val cause = (thrown as? InvocationTargetException)?.targetException ?: thrown
    val message = cause.message?.lineSequence()?.firstOrNull()?.let { ": $it" }.orEmpty()
    return "${cause.javaClass.simpleName}$message"
}

/** Sets the priority in the [raw] config, if it is [asked] for. Never throws: the VM starts with or without it. */
internal fun askRawConfig(raw: Any, asked: Boolean, builder: Result<Unit>?, log: (String) -> Unit) {
    runCatching {
        val ask: (() -> Unit)? = runCatching { rawPriorityField(raw.javaClass) }.fold(
            { field -> field?.let { { it.setBoolean(raw, true) } } },
            { thrown -> { throw thrown } },
        )
        cpuPriorityLines(asked, builder, ask).forEach(log)
    }
}

/**
 * The VM's manager logs what it starts crosvm with, after the path of the module that says it. It may log what Linux
 * prints under its own tag too, so nothing else may come before these words.
 */
private val CROSVM_ARGUMENTS =
    Regex("""^[VDIWEF] [^:]*virtmgr[^:]*: (?:\w+(?:::\w+)*: )?Running crosvm with args:""")

/** The flag as an element of its own in the list, which is in Rust's debug format: `["run", "--flag"]`. */
private val PRIORITY_ARGUMENT = Regex("""(?:\[|, )"--boost-uclamp(?:"|=)""")

/** Whether [line], one of [dev.silas.vmdroid.vm.SystemLog]'s, says what crosvm was started with. */
internal fun isCrosvmArguments(line: String): Boolean = CROSVM_ARGUMENTS.containsMatchIn(line)

/**
 * What the VM's system log [lines] say about whether crosvm got the priority, or null if they don't say. A long line
 * is cut, and the flag comes late in it, so only a complete list can lack it.
 */
internal fun cpuPriorityPassedLine(lines: List<String>): String? {
    val arguments = lines.lastOrNull(::isCrosvmArguments) ?: return null
    return "Linux's CPUs: " + when {
        PRIORITY_ARGUMENT.containsMatchIn(arguments) -> "Android passed the priority on"
        arguments.endsWith("\"]") -> "Android did not pass the priority on"
        else -> "could not tell whether Android passed the priority on"
    }
}
