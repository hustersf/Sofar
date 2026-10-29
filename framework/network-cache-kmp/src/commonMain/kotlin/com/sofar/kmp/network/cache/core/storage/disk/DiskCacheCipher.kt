package com.sofar.kmp.network.cache.core.storage.disk

import okio.Path

internal expect class DiskCacheCipher(cachePath: Path) {
  fun warmUpKey()
  fun encrypt(data: ByteArray, aad: ByteArray? = null): ByteArray?
  fun decrypt(data: ByteArray, aad: ByteArray? = null): ByteArray?
}
