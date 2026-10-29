
package com.sofar.kmp.network.cache.ktor

import com.sofar.kmp.network.cache.core.NetworkCache
import com.sofar.kmp.network.cache.core.key.CacheKeyGenerator
import com.sofar.kmp.network.cache.core.monitor.ISdkLogger
import com.sofar.kmp.network.cache.core.policy.LoadPolicy
import com.sofar.kmp.network.cache.core.storage.CacheStorageManager
import com.sofar.kmp.network.cache.core.utils.PlatformUtils
import com.sofar.kmp.network.cache.ktor.exception.HttpException
import com.sofar.kmp.network.engine.NetworkEngine
import io.ktor.client.call.body
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.request
import io.ktor.client.utils.EmptyContent
import io.ktor.http.ContentType
import io.ktor.http.URLBuilder
import io.ktor.http.appendEncodedPathSegments
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.http.encodedPath
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import io.ktor.util.AttributeKey
import io.ktor.util.reflect.TypeInfo
import io.ktor.util.reflect.typeInfo
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.core.Input
import kotlinx.atomicfu.AtomicBoolean
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@PublishedApi
internal const val TAG = "CacheExecutor"
private const val CACHE_ACK_TIMEOUT_MS = 500L
private const val CACHE_ACK_POLL_INTERVAL_MS = 5L

/**
 * 缓存 Key 的 AttributeKey，用于在作用域内透传。
 */
@PublishedApi
internal val CustomCacheKeyAttr = AttributeKey<String>("NetworkCache.CustomKey")

/**
 * 在 HttpRequestBuilder 作用域内指定自定义缓存 Key。
 * 指定后，SDK 将忽略默认生成规则 (Method|URL|Body)。
 */
fun HttpRequestBuilder.cacheKey(key: String) {
  attributes.put(CustomCacheKeyAttr, key)
}

/**
 * 核心扩展函数：在 NetworkEngine 上直接发起带缓存策略的网络请求。
 *
 * reified T 用于在运行时获取响应类型信息，
 * 自动解析 KSerializer<T>，实现缓存数据读写。
 */
inline fun <reified T> NetworkEngine.cacheExecute(
  loadPolicy: LoadPolicy = LoadPolicy.DEFAULT,
  ttl: Duration = Duration.ZERO,
  dispatcher: CoroutineDispatcher = Dispatchers.IO,
  noinline requestBlock: HttpRequestBuilder.() -> Unit
): Flow<T> {
  // 1. 安全检查：如果没初始化缓存，直接回退到纯网络请求
  if (!NetworkCache.isInitialized()) {
    return fallbackExecute(dispatcher, requestBlock)
  }

  val engine = this
  val cacheConfig = NetworkCache.get().config
  val isPipeSafe = atomic(true)

  val sourceFlow = flow {
    val logger = cacheConfig.logger
    val serializer = NetworkEngine.sdkJson.serializersModule.serializer<T>()

    // 组装 Ktor 请求上下文并处理 URL 转换
    val requestBuilder = HttpRequestBuilder().apply(requestBlock)
    val urlBuilder = engine.resolveUrlBuilder(requestBuilder.url)
    val fullUrl = urlBuilder.buildString()
    val urlPath = urlBuilder.encodedPath

    // 尝试获取业务注入的自定义 Key
    val userDefinedKey = requestBuilder.attributes.getOrNull(CustomCacheKeyAttr)

    // 计算 CacheKey
    val cacheKey = if (userDefinedKey.isNullOrBlank()) {
      // 业务未指定，走默认生成规则
      CacheKeyGenerator.generate(
        method = requestBuilder.method.value,
        url = fullUrl,
        body = extractBody(requestBuilder)
      )
    } else {
      // 对自定义 Key 进行 MD5 哈希处理，确保其符合统一的磁盘文件命名规范
      CacheKeyGenerator.generate(userDefinedKey)
    }

    // 解析最终的 TTL 和 LoadPolicy
    val finalTtlMillis = if (ttl.isPositive()) ttl.inWholeMilliseconds else cacheConfig.ttlMillis
    val finalLoadPolicy = if (loadPolicy != LoadPolicy.DEFAULT) loadPolicy else cacheConfig.loadPolicy

    val doReadCache = suspend {
      readCache(
        serializer = serializer,
        cacheKey = cacheKey,
        urlPath = urlPath,
        ttlMillis = finalTtlMillis,
        isPipeSafe = isPipeSafe,
      )
    }
    val doRequestNetwork = suspend {
      requestNetwork(
        engine = engine,
        serializer = serializer,
        requestBuilder = requestBuilder,
        cacheKey = cacheKey,
        urlPath = urlPath,
        ttlMillis = finalTtlMillis,
        typeInfo = typeInfo<T>(),
      )
    }

    executeStrategy(
      loadPolicy = finalLoadPolicy,
      logger = logger,
      urlPath = urlPath,
      isPipeSafe = isPipeSafe,
      doReadCache = doReadCache,
      doRequestNetwork = doRequestNetwork,
    )
  }

  val targetFlow = if (cacheConfig.deduplicateResponse) {
    sourceFlow.distinctUntilChanged()
  } else {
    sourceFlow
  }

  return targetFlow
    .flowOn(dispatcher)
    .onEach {
      // 缓存已穿过 flowOn 异步通道，可释放等待中的网络异常。
      isPipeSafe.value = true
    }
}

/**
 * 安全检查回退逻辑
 */
@PublishedApi
internal inline fun <reified T> NetworkEngine.fallbackExecute(
  dispatcher: CoroutineDispatcher,
  noinline requestBlock: HttpRequestBuilder.() -> Unit
): Flow<T> = flow {
  val requestBuilder = HttpRequestBuilder().apply(requestBlock)
  emit(
    executeNetworkCall<T>(
      requestBuilder = requestBuilder,
      typeInfo = typeInfo<T>(),
    )
  )
}.flowOn(dispatcher)

/**
 * 处理 URL 转换逻辑
 */
@PublishedApi
internal fun NetworkEngine.resolveUrlBuilder(requestUrl: URLBuilder): URLBuilder {
  return if (requestUrl.host.isNotEmpty()) {
    URLBuilder().takeFrom(requestUrl)
  } else {
    URLBuilder(config.baseUrl).apply {
      appendEncodedPathSegments(requestUrl.encodedPathSegments)
      encodedParameters.appendAll(requestUrl.encodedParameters.build())
      if (requestUrl.fragment.isNotEmpty()) {
        fragment = requestUrl.fragment
      }
    }
  }
}

/**
 * 执行具体的缓存策略逻辑：根据 LoadPolicy 状态机流转
 */
@Suppress("TooGenericExceptionCaught")
@PublishedApi
internal suspend fun executeStrategy(
  loadPolicy: LoadPolicy,
  logger: ISdkLogger,
  urlPath: String,
  isPipeSafe: AtomicBoolean,
  doReadCache: suspend () -> Unit,
  doRequestNetwork: suspend () -> Unit
) {
  when (loadPolicy) {
    LoadPolicy.CACHE_ONLY -> {
      doReadCache()
    }

    LoadPolicy.NETWORK_ONLY -> {
      doRequestNetwork()
    }

    LoadPolicy.CACHE_THEN_NETWORK -> {
      doReadCache()
      try {
        doRequestNetwork()
      } catch (t: Throwable) {
        waitForCacheConsumptionIfNeeded(
          isPipeSafe = isPipeSafe,
          logger = logger,
          urlPath = urlPath,
        )
        throw t
      }
    }

    else -> {
      logger.e(TAG, "invalid load policy: $loadPolicy, fallback to network_only")
      doRequestNetwork()
    }
  }
}

/**
 * 提取请求体 (Internal helper)
 */
@PublishedApi
internal fun extractBody(requestBuilder: HttpRequestBuilder): String? {
  return runCatching {
    val body = requestBuilder.body

    // 1. 过滤流式或空内容
    if (isStreamingContent(body)) return@runCatching null

    // 2. Content-Type 过滤
    if (!isSupportedContentType(requestBuilder.contentType())) return@runCatching null

    // 3. 多类型提取逻辑
    resolveTextBody(body, requestBuilder.bodyType)
  }.getOrNull()
}

private fun isStreamingContent(body: Any): Boolean {
  return body is EmptyContent || body is ByteReadChannel || body is Input
}

private fun isSupportedContentType(contentType: ContentType?): Boolean {
  if (contentType == null) return false
  return contentType.match(ContentType.Application.Json) ||
      contentType.match(ContentType.Application.FormUrlEncoded) ||
      contentType.match(ContentType.Application.Xml) ||
      contentType.match(ContentType.Text.Any)
}

private fun resolveTextBody(body: Any, bodyType: TypeInfo?): String? {
  return when (body) {
    is String -> body
    is ByteArray -> body.decodeToString()
    is TextContent -> body.text
    is FormDataContent -> body.toString()
    else -> {
      // 只有当明确标记为支持的文本类型时，才尝试对业务 Data Class 进行序列化
      val serializer = CacheSerializer.resolveSerializer(bodyType)
      if (serializer != null) {
        CacheSerializer.encodeToString(serializer, body)
      } else {
        null
      }
    }
  }
}

/**
 * 读取缓存 (Internal helper)
 */
@Suppress("TooGenericExceptionCaught")
@PublishedApi
internal suspend fun <T> FlowCollector<T>.readCache(
  serializer: KSerializer<T>,
  cacheKey: String,
  urlPath: String,
  ttlMillis: Long,
  isPipeSafe: AtomicBoolean,
) {
  val cacheConfig = NetworkCache.get().config
  val logger = cacheConfig.logger
  val monitor = cacheConfig.monitor

  try {
    val cacheEntity = CacheStorageManager.get(cacheKey)
    if (cacheEntity == null) {
      monitor.onCacheMiss(urlPath)
      return
    }

    val createTime = cacheEntity.createTime
    val now = PlatformUtils.currentTimeMillis()
    val isExpired = now - createTime > ttlMillis

    if (isExpired) {
      monitor.onCacheExpired(urlPath)
      logger.d(TAG, "cache expired: $urlPath")
      return
    }

    // 使用统一的 CacheSerializer 进行反序列化
    val cacheData = CacheSerializer.decodeFromBytes(serializer, cacheEntity.responseBodyBytes)
    isPipeSafe.value = false
    emit(cacheData)

    monitor.onCacheHit(urlPath)
    logger.d(TAG, "cache hit: $urlPath")
  } catch (e: Exception) {
    monitor.onCacheReadFailed(urlPath, e)
    logger.e(TAG, "cache read failed: $urlPath", e)
  }
}

/**
 * 发起物理网络请求并处理缓存写入 (Internal helper)
 */
@Suppress("TooGenericExceptionCaught")
@PublishedApi
internal suspend fun <T> FlowCollector<T>.requestNetwork(
  engine: NetworkEngine,
  serializer: KSerializer<T>,
  requestBuilder: HttpRequestBuilder,
  cacheKey: String,
  urlPath: String,
  ttlMillis: Long,
  typeInfo: TypeInfo,
) {
  val cacheConfig = NetworkCache.get().config
  val logger = cacheConfig.logger
  val monitor = cacheConfig.monitor

  val body = engine.executeNetworkCall<T>(
    requestBuilder = requestBuilder,
    typeInfo = typeInfo,
    onNetworkSuccess = { networkData, networkCost ->
      monitor.onNetworkSuccess(urlPath, networkCost)
      try {
        val shouldCache = cacheConfig.cachePredicate?.shouldCache(networkData as Any) ?: true
        if (shouldCache) {
          val bytes = CacheSerializer.encodeToBytes(serializer, networkData)
          CacheStorageManager.put(cacheKey, bytes, ttlMillis)
        }
      } catch (e: Exception) {
        monitor.onCacheWriteFailed(urlPath, e)
        logger.e(TAG, "cache write failed: $urlPath", e)
      }
    },
    onNetworkFailure = { throwable, networkCost ->
      monitor.onNetworkFailed(urlPath, throwable, networkCost)
      logger.e(TAG, "network failed: $urlPath", throwable)
    },
    onCancelled = {
      logger.d(TAG, "flow closed for: $urlPath")
    },
  )
  emit(body)
}

@PublishedApi
internal suspend fun waitForCacheConsumptionIfNeeded(
  isPipeSafe: AtomicBoolean,
  logger: ISdkLogger,
  urlPath: String,
) {
  if (!isPipeSafe.value) {
    logger.d(TAG, "pipe not safe, waiting for cache consumption: $urlPath")
    val startTime = PlatformUtils.currentTimeMillis()
    while (!isPipeSafe.value && (PlatformUtils.currentTimeMillis() - startTime < CACHE_ACK_TIMEOUT_MS)) {
      delay(CACHE_ACK_POLL_INTERVAL_MS.milliseconds)
    }
    if (!isPipeSafe.value) {
      logger.e(TAG, "cache consumption timeout: $urlPath")
    } else {
      logger.d(TAG, "cache consumed, releasing pipe: $urlPath")
    }
  }
}

/**
 * Ktor 网络请求统一挂起入口，供 fallbackExecute 和 requestNetwork 复用。
 */
@Suppress("TooGenericExceptionCaught")
@PublishedApi
internal suspend fun <T> NetworkEngine.executeNetworkCall(
  requestBuilder: HttpRequestBuilder,
  typeInfo: TypeInfo,
  onNetworkSuccess: (body: T, costMs: Long) -> Unit = { _, _ -> },
  onNetworkFailure: (throwable: Throwable, costMs: Long) -> Unit = { _, _ -> },
  onCancelled: () -> Unit = {},
): T {
  val networkStartTime = PlatformUtils.currentTimeMillis()

  try {
    val response = httpClient.request(requestBuilder)
    val networkCost = PlatformUtils.currentTimeMillis() - networkStartTime
    if (!response.status.isSuccess()) {
      throw HttpException(response)
    }

    val body = response.body<T>(typeInfo)
    onNetworkSuccess(body, networkCost)
    return body
  } catch (e: Exception) {
    when (e) {
      is CancellationException -> onCancelled()
      else -> {
        val networkCost = PlatformUtils.currentTimeMillis() - networkStartTime
        onNetworkFailure(e, networkCost)
      }
    }
    throw e
  }
}
