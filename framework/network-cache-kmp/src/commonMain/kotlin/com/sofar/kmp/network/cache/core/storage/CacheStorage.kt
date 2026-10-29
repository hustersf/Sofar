package com.sofar.kmp.network.cache.core.storage

interface CacheStorage {

  fun get(cacheKey: String): CacheEntity?

  fun put(entity: CacheEntity)

  fun remove(cacheKey: String)

  fun clear()
}
