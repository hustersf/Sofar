package com.sofar.kmp.demo.feature.cache.service

import com.sofar.kmp.network.cache.core.policy.LoadPolicy
import com.sofar.kmp.network.cache.ktor.cacheExecute
import com.sofar.kmp.network.cache.ktor.cacheKey
import com.sofar.kmp.network.engine.NetworkConfig
import com.sofar.kmp.network.engine.NetworkEngine
import io.ktor.client.request.url
import io.ktor.http.HttpMethod
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * httpbin /uuid 每次网络请求都会返回新的 uuid，
 * 如果拿到的是旧 uuid，说明数据来自缓存。
 */
@Serializable
data class UuidResponse(
  val uuid: String = ""
)

class CacheDemoService(
  private val engine: NetworkEngine = NetworkEngine(
    config = NetworkConfig.Builder()
      .setBaseUrl("https://httpbin.org/")
      .setDebugMode(true)
      .build()
  )
) {

  /**
   * 带缓存策略的 GET 请求。
   * loadPolicy 为 DEFAULT 时使用 NetworkCache 全局配置的策略。
   */
  fun getUuid(loadPolicy: LoadPolicy): Flow<UuidResponse> =
    engine.cacheExecute<UuidResponse>(loadPolicy = loadPolicy) {
      method = HttpMethod.Get
      url("uuid")
      // 可选：自定义缓存 Key，不设置时按 Method|URL|Body 生成
      cacheKey("kmp_demo_uuid")
    }
}
