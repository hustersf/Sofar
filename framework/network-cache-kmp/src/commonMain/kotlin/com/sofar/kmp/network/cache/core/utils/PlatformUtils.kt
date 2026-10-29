package com.sofar.kmp.network.cache.core.utils

internal expect object PlatformUtils {
  fun currentTimeMillis(): Long
  fun calculateDefaultMemorySize(fractionDivider: Int, minSize: Int, maxSize: Int): Int
}
