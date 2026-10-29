package com.sofar.kmp.network.cache.core.utils

import kotlin.math.max
import kotlin.math.min

internal actual object PlatformUtils {
  actual fun currentTimeMillis(): Long = System.currentTimeMillis()

  actual fun calculateDefaultMemorySize(fractionDivider: Int, minSize: Int, maxSize: Int): Int {
    val maxMemory = Runtime.getRuntime().maxMemory()
    val targetSize = (maxMemory / fractionDivider).toInt()
    return min(max(targetSize, minSize), maxSize)
  }
}
