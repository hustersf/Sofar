package com.sofar.kmp.network.cache.core

import com.sofar.kmp.network.cache.core.monitor.DefaultSdkLogger
import com.sofar.kmp.network.cache.core.monitor.EmptyCacheMonitor
import com.sofar.kmp.network.cache.core.monitor.ICacheMonitor
import com.sofar.kmp.network.cache.core.monitor.ISdkLogger
import com.sofar.kmp.network.cache.core.policy.LoadPolicy
import com.sofar.kmp.network.cache.core.predicate.CachePredicate
import com.sofar.kmp.network.cache.core.storage.CacheStorageManager
import com.sofar.kmp.network.cache.core.utils.PlatformUtils
import okio.Path
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmStatic
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.toDuration

/**
 * SDK 核心入口类
 * 职责：仅承接、托管业务方传入的全局配置项。
 */
class NetworkCache private constructor() {

  class Config internal constructor(
    val cachePath: Path,                     // 磁盘缓存根目录
    val maxMemorySize: Int,                 // 内存 LruCache 上限（字节）
    val maxDiskSize: Long,                  // 磁盘 LruCache 上限（字节）
    val ttl: Duration,                      // 默认 TTL
    val loadPolicy: LoadPolicy,             // 接口未配置读取策略时使用的默认策略
    val logger: ISdkLogger,                 // 调试日志处理器
    val monitor: ICacheMonitor,             // 关键节点监控器
    val deduplicateResponse: Boolean,       // 过滤连续相同响应，依赖 DTO equals()
    val cachePredicate: CachePredicate?,    // 缓存写入判断器，null 表示默认全部缓存
    val enableDiskEncryption: Boolean,      // 磁盘缓存 AES-GCM 加密开关，默认开启
  ) {
    val ttlMillis: Long get() = ttl.inWholeMilliseconds
  }

  class Builder(
    private val cachePath: Path,
  ) {
    private var maxMemorySize: Int = calculateDefaultMemorySize()
    private var maxDiskSize: Long = DEFAULT_DISK_CACHE_SIZE
    private var ttl: Duration = DEFAULT_TTL
    private var loadPolicy: LoadPolicy = DEFAULT_LOAD_POLICY
    private var logger: ISdkLogger = DefaultSdkLogger(isDebug = false)
    private var monitor: ICacheMonitor = EmptyCacheMonitor()
    private var deduplicateResponse: Boolean = false
    private var cachePredicate: CachePredicate? = null
    private var enableDiskEncryption: Boolean = true

    fun setMaxMemorySize(sizeInBytes: Int) = apply { this.maxMemorySize = sizeInBytes }
    fun setMaxDiskSize(sizeInBytes: Long) = apply { this.maxDiskSize = sizeInBytes }

    /**
     * 供 Kotlin 调用：直接传 Duration (例如 5.minutes)
     */
    fun setTtl(duration: Duration) = apply {
      if (duration.isPositive()) {
        this.ttl = duration
      }
    }

    /**
     * 供 Java/Swift 调用：传数值和单位
     */
    fun setTtl(ttl: Long, unit: DurationUnit) = apply {
      if (ttl > 0L) {
        this.ttl = ttl.toDuration(unit)
      }
    }

    /**
     * 设置 SDK 全局默认加载策略。
     */
    fun setLoadPolicy(loadPolicy: LoadPolicy) = apply {
      if (loadPolicy != LoadPolicy.DEFAULT) {
        this.loadPolicy = loadPolicy
      }
    }

    /**
     * 设置自定义的调试日志处理器。
     */
    fun setLogger(logger: ISdkLogger) = apply { this.logger = logger }

    /**
     * 设置自定义的关键节点监控器。
     */
    fun setMonitor(monitor: ICacheMonitor) = apply { this.monitor = monitor }

    /**
     * 开启后自动过滤连续相同的响应数据。
     */
    fun setDeduplicateResponse(enabled: Boolean) = apply { this.deduplicateResponse = enabled }

    /**
     * 设置缓存写入判断器。
     */
    fun setCachePredicate(predicate: CachePredicate) = apply { this.cachePredicate = predicate }

    /**
     * 关闭磁盘缓存加密。
     */
    fun disableDiskEncryption() = apply { this.enableDiskEncryption = false }

    fun build(): Config {
      return Config(
        cachePath = cachePath,
        maxMemorySize = maxMemorySize,
        maxDiskSize = maxDiskSize,
        ttl = ttl,
        loadPolicy = loadPolicy,
        logger = logger,
        monitor = monitor,
        deduplicateResponse = deduplicateResponse,
        cachePredicate = cachePredicate,
        enableDiskEncryption = enableDiskEncryption,
      )
    }

    private fun calculateDefaultMemorySize(): Int {
      return PlatformUtils.calculateDefaultMemorySize(
        MEMORY_FRACTION_DIVIDER,
        MIN_MEMORY_CACHE_SIZE,
        MAX_MEMORY_CACHE_SIZE
      )
    }
  }

  @Volatile
  private var _config: Config? = null

  val config: Config
    get() = _config ?: error("NetworkCache must be initialized via NetworkCache.init() first.")

  private fun initConfig(config: Config) {
    this._config = config
  }

  private object Holder {
    val INSTANCE = NetworkCache()
  }

  companion object {
    private const val KB = 1024
    private const val MB = 1024 * KB
    private const val DEFAULT_DISK_CACHE_SIZE = 50L * MB
    private val DEFAULT_TTL = 300.seconds
    private val DEFAULT_LOAD_POLICY = LoadPolicy.CACHE_THEN_NETWORK
    private const val MEMORY_FRACTION_DIVIDER = 16
    private const val MIN_MEMORY_CACHE_SIZE = 4 * MB
    private const val MAX_MEMORY_CACHE_SIZE = 32 * MB

    @JvmStatic
    fun get(): NetworkCache = Holder.INSTANCE

    @JvmStatic
    fun isInitialized(): Boolean = Holder.INSTANCE._config != null

    /**
     * 初始化入口。
     */
    @JvmStatic
    fun init(config: Config) {
      if (isInitialized()) return
      Holder.INSTANCE.initConfig(config)
      CacheStorageManager.preload()
    }

    /**
     * 清除所有缓存数据。
     */
    @JvmStatic
    fun clearAll() {
      CacheStorageManager.clearAll()
    }
  }
}
