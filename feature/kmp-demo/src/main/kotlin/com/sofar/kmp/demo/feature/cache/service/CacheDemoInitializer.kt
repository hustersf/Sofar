package com.sofar.kmp.demo.feature.cache.service

import android.content.Context
import com.sofar.kmp.network.cache.core.NetworkCache
import com.sofar.kmp.network.cache.core.monitor.DefaultSdkLogger
import com.sofar.kmp.network.cache.core.monitor.ICacheMonitor
import com.sofar.kmp.network.cache.core.policy.LoadPolicy
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okio.Path.Companion.toOkioPath
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * network-cache-kmp 初始化入口（Demo 用）。
 *
 * NetworkCache 是全局单例，只有第一次 init 生效，所以 monitor 事件通过 [events] 广播给页面。
 */
object CacheDemoInitializer {

  private val _events = MutableSharedFlow<String>(extraBufferCapacity = 64)
  val events: SharedFlow<String> = _events.asSharedFlow()

  /**
   * 最近一次请求是否已经拿到网络结果，用于在 Demo 中区分本次发射来自缓存还是网络。
   * NetworkCache 不会标记数据来源，这里借助 monitor 回调做近似判断。
   */
  @Volatile
  var networkArrived: Boolean = false

  fun init(context: Context) {
    if (NetworkCache.isInitialized()) return
    val cacheDir = File(context.applicationContext.cacheDir, "kmp_network_cache")
    NetworkCache.init(
      NetworkCache.Builder(cacheDir.toOkioPath())
        // TTL >= 5min 时才会写入磁盘缓存，否则只走内存缓存
        .setTtl(10.minutes)
        .setLoadPolicy(LoadPolicy.CACHE_THEN_NETWORK)
        .setLogger(DefaultSdkLogger(isDebug = true))
        .setMonitor(DemoCacheMonitor())
        .build()
    )
  }

  private class DemoCacheMonitor : ICacheMonitor {
    override fun onCacheHit(urlPath: String) {
      _events.tryEmit("monitor: cache hit, path=$urlPath")
    }

    override fun onCacheMiss(urlPath: String) {
      _events.tryEmit("monitor: cache miss, path=$urlPath")
    }

    override fun onCacheExpired(urlPath: String) {
      _events.tryEmit("monitor: cache expired, path=$urlPath")
    }

    override fun onCacheReadFailed(urlPath: String, throwable: Throwable) {
      _events.tryEmit("monitor: cache read error, path=$urlPath, ${throwable.message}")
    }

    override fun onCacheWriteFailed(urlPath: String, throwable: Throwable) {
      _events.tryEmit("monitor: cache write error, path=$urlPath, ${throwable.message}")
    }

    override fun onNetworkSuccess(urlPath: String, costMs: Long) {
      networkArrived = true
      _events.tryEmit("monitor: network success, path=$urlPath, cost=${costMs}ms")
    }

    override fun onNetworkFailed(urlPath: String, throwable: Throwable, costMs: Long) {
      _events.tryEmit("monitor: network error, path=$urlPath, ${throwable.message}")
    }
  }
}
