package dev.silas.vmdroid.avf

import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/*
 * What Android offers beyond what the app always sets. The framework's classes don't exist in unit tests, so these
 * take what [Avf] read from them.
 */

/** Names of methods that could have something to do with how fast the VM runs. */
private val OF_INTEREST = Regex(
    "boost|uclamp|hugepage|cpu|balloon|affinity|priorit|perform|sched|latency|thread|power|idle|vcpu",
    RegexOption.IGNORE_CASE,
)

private const val OPTIONS_LINE_CHARACTERS = 600

/** The Log's line about the methods that [read] returns, each as class, method name and parameter types. */
internal fun vmOptionsLine(read: () -> List<Triple<String, String, List<String>>>): String {
    val found = runCatching(read).map { methods ->
        methods.filter { (_, name) -> OF_INTEREST.containsMatchIn(name) }
            .map { (owner, name, parameters) -> "$owner.$name(${parameters.joinToString()})" }
            .sorted()
            .joinToString()
            .ifEmpty { "none of the kind looked for" }
    }.getOrElse { "not readable (${it.javaClass.simpleName})" }
    val line = "Android's VM options: $found"
    return if (line.length <= OPTIONS_LINE_CHARACTERS) line else line.take(OPTIONS_LINE_CHARACTERS - 1) + "…"
}

/** Android's switch for the priority of the VM's CPUs, on `VirtualMachineConfig.Builder`, or null. */
internal fun cpuPriorityMethod(builder: Class<*>): Method? = builder.methods.firstOrNull {
    it.name == "setShouldBoostUclamp" && it.parameterTypes.singleOrNull() == Boolean::class.javaPrimitiveType
}

/**
 * Turns the priority on with [ask] if it is [asked] for, and returns what the Log says about it, if anything.
 * [ask] is null when Android has no switch. A refusal does not keep the VM from starting.
 */
internal fun cpuPriorityLine(asked: Boolean, ask: (() -> Unit)?): String? = when {
    !asked -> null
    ask == null -> "Linux's CPUs: this Android has no priority switch"
    else -> try {
        ask()
        "Linux's CPUs: priority asked for"
    } catch (e: Exception) {
        // Reflection wraps what the called method threw.
        val cause = (e as? InvocationTargetException)?.targetException ?: e
        val message = cause.message?.lineSequence()?.firstOrNull()?.let { ": $it" }.orEmpty()
        "Linux's CPUs: Android refused the priority (${cause.javaClass.simpleName}$message)"
    }
}
