package dev.silas.vmdroid.vm

import dev.silas.vmdroid.BuildConfig

/** Says which build this is, so that a pasted Log tells. [commit] is as app/build.gradle.kts found it. */
fun buildLine(version: String, commit: String, type: String) = "VM Droid $version ($commit), $type"

val THIS_BUILD = buildLine(BuildConfig.VERSION_NAME, BuildConfig.COMMIT, BuildConfig.BUILD_TYPE)
