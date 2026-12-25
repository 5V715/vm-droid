package dev.silas.vmdroid

import android.content.SharedPreferences
import java.lang.reflect.Proxy

/** Stored settings that hold [values]. Only reading is there. */
internal fun preferences(values: Map<String, Any>) = Proxy.newProxyInstance(
    SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
) { _, method, args ->
    check(method.name in setOf("getString", "getInt", "getBoolean")) { method.name }
    values[args[0]] ?: args[1]
} as SharedPreferences
