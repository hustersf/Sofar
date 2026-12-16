
package com.sofar.kmp.network

import com.sofar.kmp.network.engine.NetworkConfig
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory

expect fun platform(): String

/**
 * 平台引擎扩展项（不透明）。
 *
 * - 只能由 SDK 在平台源集中创建（构造器 internal，外部模块无法继承）
 * - common 层只负责持有和传递，具体含义由各平台的 [applyPlatformExtensions] 解释
 * - 平台代码创建实例后，可以交给 common 业务代码，再通过
 *   [NetworkConfig.Builder.addPlatformExtension] 传给 SDK
 *
 * 当前提供的扩展：
 * - Android：`configureOkHttp` / `okHttpExtension`、`setLocalTls` / `localTlsExtension`
 * - iOS：`addProtocolClass`
 */
abstract class PlatformEngineExtension internal constructor() {
  /**
   * 为 true 时，SDK 跳过内置证书策略（trustAll / trustedCerts 对应的引擎配置），
   * 由该扩展全权负责 TLS。
   */
  internal open val replacesCertificatePolicy: Boolean get() = false
}

/**
 * 由平台决定使用的 HttpClient 引擎（显式指定，不依赖 Ktor ServiceLoader 的默认引擎）。
 * - Android：默认 OkHttp；setLocalTls 指定 LocalTlsEngine.CIO 时为 CIO（由使用方选择，用于非标准 SNI）
 * - iOS：Darwin
 */
internal expect fun selectEngineFactory(config: NetworkConfig): HttpClientEngineFactory<HttpClientEngineConfig>

/**
 * 校验扩展项组合（类型是否属于当前平台、是否冲突、是否缺少必要配置）。
 * 在 [NetworkConfig.Builder.build] 中调用，配置错误立即抛 IllegalArgumentException。
 */
internal expect fun validatePlatformExtensions(config: NetworkConfig)

/**
 * 把属于当前平台的扩展项汇总后应用到引擎。
 * 在 NetworkEngine 所有配置阶段的最后执行；扩展项已在 build() 时由 [validatePlatformExtensions] 校验。
 */
internal expect fun HttpClientConfig<*>.applyPlatformExtensions(config: NetworkConfig)

expect fun HttpClientConfig<*>.configureTrustAll()
expect fun HttpClientConfig<*>.configureCustomCertificate(pemContents: List<String>)