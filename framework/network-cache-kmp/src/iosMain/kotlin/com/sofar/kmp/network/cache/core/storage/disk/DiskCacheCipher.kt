package com.sofar.kmp.network.cache.core.storage.disk

import okio.Path

/**
 * iOS 端暂未实现加解密：直接透传明文。
 */
internal actual class DiskCacheCipher actual constructor(
  cachePath: Path
) {
  actual fun warmUpKey() {}

  actual fun encrypt(
    data: ByteArray,
    aad: ByteArray?
  ): ByteArray? {
    return data
  }

  actual fun decrypt(
    data: ByteArray,
    aad: ByteArray?
  ): ByteArray? {
    return data
  }
}
