package com.sofar.kmp.network.cache.core.utils

import platform.Foundation.NSDate
import platform.Foundation.NSProcessInfo
import platform.Foundation.timeIntervalSince1970
import kotlin.math.max
import kotlin.math.min

internal actual object PlatformUtils {
  private const val SECONDS_TO_MILLISECONDS = 1000

  private const val BYTES_PER_KB = 1024L
  private const val BYTES_PER_MB = BYTES_PER_KB * 1024L
  private const val BYTES_PER_GB = BYTES_PER_MB * 1024L

  private const val DEVICE_RAM_16GB = 16L
  private const val DEVICE_RAM_8GB = 8L
  private const val DEVICE_RAM_6GB = 6L
  private const val DEVICE_RAM_4GB = 4L

  private const val CACHE_SIZE_FOR_16GB_RAM = 512L
  private const val CACHE_SIZE_FOR_8GB_RAM = 256L
  private const val CACHE_SIZE_FOR_6GB_RAM = 192L
  private const val CACHE_SIZE_FOR_4GB_RAM = 128L
  private const val CACHE_SIZE_FOR_LOW_RAM = 64L

  actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * SECONDS_TO_MILLISECONDS).toLong()

  actual fun calculateDefaultMemorySize(fractionDivider: Int, minSize: Int, maxSize: Int): Int {
    val physicalMemory = NSProcessInfo.processInfo.physicalMemory.toLong()

    val usableMemory = when {
      physicalMemory >= DEVICE_RAM_16GB * BYTES_PER_GB ->
        CACHE_SIZE_FOR_16GB_RAM * BYTES_PER_MB
      physicalMemory >= DEVICE_RAM_8GB * BYTES_PER_GB ->
        CACHE_SIZE_FOR_8GB_RAM * BYTES_PER_MB
      physicalMemory >= DEVICE_RAM_6GB * BYTES_PER_GB ->
        CACHE_SIZE_FOR_6GB_RAM * BYTES_PER_MB
      physicalMemory >= DEVICE_RAM_4GB * BYTES_PER_GB ->
        CACHE_SIZE_FOR_4GB_RAM * BYTES_PER_MB
      else ->
        CACHE_SIZE_FOR_LOW_RAM * BYTES_PER_MB
    }
    val targetSize = (usableMemory / fractionDivider).toInt()
    return min(max(targetSize, minSize), maxSize)
  }
}
