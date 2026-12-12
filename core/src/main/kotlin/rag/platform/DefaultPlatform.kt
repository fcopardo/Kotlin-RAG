package rag.platform

import rag.platform.jvm.JvmPlatform

/**
 * The [Platform] core uses unless it is given another (SPEC §23). The one place core names the JVM: in a multiplatform
 * build this becomes an `expect val` with one `actual` per target.
 */
val defaultPlatform: Platform = JvmPlatform
