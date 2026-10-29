package com.sofar.kmp.network.cache.core.key

import okio.ByteString.Companion.encodeUtf8

object CacheKeyGenerator {

  private const val SEPARATOR = "|"

  fun generate(
    method: String,
    url: String,
    body: String? = null
  ): String {
    val rawKey = buildRawKey(method, url, body)
    return generate(rawKey)
  }

  fun generate(key: String): String {
    return key.encodeUtf8().md5().hex()
  }

  private fun buildRawKey(method: String, url: String, body: String?): String {
    return buildString {
      append(method)
      append(SEPARATOR)
      append(url)
      body?.let {
        append(SEPARATOR)
        append(it)
      }
    }
  }
}
