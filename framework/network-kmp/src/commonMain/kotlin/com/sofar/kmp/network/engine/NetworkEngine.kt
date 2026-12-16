package com.sofar.kmp.network.engine

import com.sofar.kmp.network.applyPlatformExtensions
import com.sofar.kmp.network.configureCustomCertificate
import com.sofar.kmp.network.configureTrustAll
import com.sofar.kmp.network.engine.plugin.ConcurrencyLimitPlugin
import com.sofar.kmp.network.selectEngineFactory
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.plugins.logging.SIMPLE
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

/**
 * 网络请求驱动引擎
 * 负责 Ktor [HttpClient] 的具体实例化，包含序列化配置、超时拦截、日志打印及 SSL 证书策略。
 *
 * HttpClient 按固定阶段配置。Ktor 的 engine {} / OkHttpConfig.config {} 均按注册顺序执行，
 * 后执行的覆盖先执行的，因此阶段顺序即优先级：
 *   ① 核心插件  ② 接入方配置  ③ SDK 证书策略  ④ 平台扩展（优先级最高）
 */
class NetworkEngine(
  val config: NetworkConfig,
  // Ktor 使用配置函数(Plugin)替代了 OkHttp 的 Interceptor
  private val httpClientConfig: HttpClientConfig<*>.() -> Unit = {}
) {

  companion object {
    val sdkJson = Json {
      ignoreUnknownKeys = true
      coerceInputValues = true
      isLenient = true
      encodeDefaults = true
    }
  }

  private val clientDelegate = lazy {
// 显式指定引擎：classpath 上有多个引擎时，Ktor 默认引擎由 ServiceLoader 决定，顺序不可控
    HttpClient(selectEngineFactory(config)) {
      installCorePlugins()              // ①
      applyIntegratorConfig()           // ②
      applyCertificatePolicy()          // ③
      applyPlatformExtensions(config)   // ④

      // 异常处理 (类似 ResultCallAdapter)
      expectSuccess = false // 允许非 200 状态码进入 body 处理逻辑
    }
  }

  val httpClient: HttpClient by clientDelegate

  /**
   * 释放 HttpClient 及其引擎资源（连接池、线程）。
   * 跨网段场景：trustAll 探测拿到 SNI 后先 close，再用新配置重建 NetworkEngine。
   * client 未初始化时不会触发创建。
   */
  fun close() {
    if (clientDelegate.isInitialized()) {
      httpClient.close()
    }
  }

  // ① 序列化、超时、日志、并发限制、baseUrl
  private fun HttpClientConfig<*>.installCorePlugins() {
    // 核心序列化配置 (替代 asConverterFactory)
    install(ContentNegotiation) {
      json(sdkJson)
    }

// 设置超时
    install(HttpTimeout) {
      connectTimeoutMillis = config.connectTimeout
      socketTimeoutMillis = config.socketTimeout
      requestTimeoutMillis = config.requestTimeout
    }

// 日志
    if (config.debugMode) {
      install(Logging) {
        logger = Logger.SIMPLE
        level = LogLevel.ALL
      }
    }

    if (config.maxConcurrentRequests > 0) {
      install(ConcurrencyLimitPlugin) {
        maxConcurrentRequests = config.maxConcurrentRequests
      }
    }

    // 基础请求配置 (替代 baseUrl)
    defaultRequest {
      url(config.baseUrl)
      contentType(ContentType.Application.Json)
    }
  }

  // ② 接入方 Ktor 层配置与业务拦截器
  private fun HttpClientConfig<*>.applyIntegratorConfig() {
    // 注入外部配置（如自定义 Header 等，替代拦截器）
    httpClientConfig(this)

    // 注入接入方自定义拦截器插件
    if (config.interceptors.isNotEmpty()) {
      val businessPlugin = createBusinessInterceptorPlugin(config.interceptors)
      install(businessPlugin)
    }
  }

  // ③ SDK 内置证书策略；有平台扩展全权接管 TLS 时跳过
  private fun HttpClientConfig<*>.applyCertificatePolicy() {
    if (config.platformExtensions.any { it.replacesCertificatePolicy }) return
    when {
      // 信任所有
      config.trustAll -> configureTrustAll()
      // 判断是否有自定义证书：生产模式，实现“手动信任”
      config.trustedCerts.isNotEmpty() -> configureCustomCertificate(config.trustedCerts)
    }
  }
}
