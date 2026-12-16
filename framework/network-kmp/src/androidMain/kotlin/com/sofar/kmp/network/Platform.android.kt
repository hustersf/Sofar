package com.sofar.kmp.network

import android.annotation.SuppressLint
import com.sofar.kmp.network.engine.NetworkConfig
import com.sofar.kmp.network.engine.OkHttpExtension
import com.sofar.kmp.network.tls.LocalTlsConfig
import com.sofar.kmp.network.tls.LocalTlsEngine
import com.sofar.kmp.network.tls.LocalTlsExtension
import com.sofar.kmp.network.tls.LocalTlsInstaller
import com.sofar.kmp.network.tls.isIpLiteral
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.cio.CIO
import io.ktor.client.engine.cio.CIOEngineConfig
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import io.ktor.http.Url
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

actual fun platform() = "Android"

/** Android：Local TLS 指定 [LocalTlsEngine.CIO] 时使用 CIO，其余一律显式使用 OkHttp */
internal actual fun selectEngineFactory(config: NetworkConfig): HttpClientEngineFactory<HttpClientEngineConfig> =
  if (config.localTlsConfig()?.engine == LocalTlsEngine.CIO) CIO else OkHttp

private fun NetworkConfig.localTlsConfig(): LocalTlsConfig? =
  platformExtensions.filterIsInstance<LocalTlsExtension>().firstOrNull()?.config

/**
 * Android：在 NetworkConfig.build() 时校验扩展项组合。
 * - 只接受 Local TLS / OkHttp 定制两类扩展
 * - setLocalTls 至多一次，且需要 trustedCerts 或 trustAll 作为信任来源
 * - CIO 引擎时不能同时使用 configureOkHttp（OkHttpCustomizer 无处应用）
 * - OKHTTP 引擎 + SNI（DNS 映射）时 baseUrl 的 host 必须是设备 IP
 * SNI 是否满足 OkHttp 的 URL host 规则不在此校验，由 OkHttp 在请求时判断。
 */
internal actual fun validatePlatformExtensions(config: NetworkConfig) {
  val extensions = config.platformExtensions
  if (extensions.isEmpty()) return

  val unsupported = extensions.filterNot { it is LocalTlsExtension || it is OkHttpExtension }
  require(unsupported.isEmpty()) {
    "Unsupported platform extensions on Android: ${unsupported.map { it::class.simpleName }}"
  }
  val localTls = extensions.filterIsInstance<LocalTlsExtension>()
  require(localTls.size <= 1) { "setLocalTls can only be applied once per NetworkConfig" }
  require(localTls.isEmpty() || config.trustAll || config.trustedCerts.isNotEmpty()) {
    "setLocalTls requires NetworkConfig.trustedCerts or trustAll"
  }
  val tls = localTls.firstOrNull()?.config ?: return
  require(extensions.none { it is OkHttpExtension } || tls.engine != LocalTlsEngine.CIO) {
    "configureOkHttp is not supported together with LocalTlsEngine.CIO"
  }
  require(tls.engine != LocalTlsEngine.OKHTTP || tls.sni == null || Url(config.baseUrl).host.isIpLiteral()) {
    "LocalTlsEngine.OKHTTP with sni requires baseUrl host to be the device IP: ${config.baseUrl}"
  }
}

/**
 * Android：按实际引擎类型应用扩展项（组合已由 [validatePlatformExtensions] 校验）。
 * - OkHttp：汇总到同一个 OkHttpConfig.config {}；执行顺序 Local TLS → 业务 OkHttpCustomizer（优先级最高）。
 *   该 config 块在每次创建 OkHttpClient 时执行（Ktor 按超时配置缓存多个 client）。
 * - CIO：仅 Local TLS 指定 [LocalTlsEngine.CIO] 时使用；不支持 OkHttpCustomizer。
 */
internal actual fun HttpClientConfig<*>.applyPlatformExtensions(config: NetworkConfig) {
  val extensions = config.platformExtensions
  if (extensions.isEmpty()) return

  val localTls = extensions.filterIsInstance<LocalTlsExtension>()
  val customizers = extensions.filterIsInstance<OkHttpExtension>().map { it.customizer }

// 在 engine {} 外创建：TrustManager / SSLContext 按 HttpClient 共享，配置错误也能在此立即暴露
  val localTlsInstaller = localTls.firstOrNull()?.let { LocalTlsInstaller(it.config, config) }

  onEngineConfig { engineConfig ->
    when (engineConfig) {
      is OkHttpConfig -> engineConfig.config {
        localTlsInstaller?.install(this)
        customizers.forEach { it.customize(this) }
      }

      is CIOEngineConfig -> localTlsInstaller?.install(engineConfig)

      else -> error("Unsupported engine on Android: ${engineConfig::class.simpleName}")
    }
  }
}

/**
 * 以实际引擎配置类型执行 [block]。
 * 不能用 `this as HttpClientConfig<OkHttpConfig>`：泛型擦除使强转恒成功，引擎为 CIO 时会在运行时抛 ClassCastException。
 */
@Suppress("UNCHECKED_CAST")
private fun HttpClientConfig<*>.onEngineConfig(block: (HttpClientEngineConfig) -> Unit) {
  (this as HttpClientConfig<HttpClientEngineConfig>).engine { block(this) }
}

@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
actual fun HttpClientConfig<*>.configureTrustAll() {
  onEngineConfig { engineConfig ->
    (engineConfig as? OkHttpConfig)?.config {
      val trustAllCerts = arrayOf<TrustManager>(object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {
          // 忽略客户端证书验证
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
          // 忽略服务器证书验证
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
      })

      val sslContext = SSLContext.getInstance("SSL").apply {
        init(null, trustAllCerts, SecureRandom())
      }

      sslSocketFactory(sslContext.socketFactory, trustAllCerts[0] as X509TrustManager)
      hostnameVerifier { _, _ -> true }
    }
  }
}

actual fun HttpClientConfig<*>.configureCustomCertificate(pemContents: List<String>) {
  onEngineConfig { engineConfig ->
    (engineConfig as? OkHttpConfig)?.config {
      val cf = CertificateFactory.getInstance("X.509")
      val keyStoreType = KeyStore.getDefaultType()
      val keyStore = KeyStore.getInstance(keyStoreType).apply {
        load(null, null)
        pemContents.forEachIndexed { index, pemContent ->
          val certificates = cf.generateCertificates(pemContent.byteInputStream(Charsets.UTF_8))
          certificates.forEachIndexed { certIndex, certificate ->
            setCertificateEntry("ca_${index}_$certIndex", certificate)
          }
        }
      }

      val tmfAlgorithm = TrustManagerFactory.getDefaultAlgorithm()
      val tmf = TrustManagerFactory.getInstance(tmfAlgorithm).apply {
        init(keyStore)
      }
      val trustManagers = tmf.trustManagers
      val trustManager = trustManagers[0] as X509TrustManager
      val sslContext = SSLContext.getInstance("TLS").apply {
        init(null, trustManagers, SecureRandom())
      }
      sslSocketFactory(sslContext.socketFactory, trustManager)
      // 忽略域名/IP 匹配
      hostnameVerifier { _, _ -> true }
    }
  }
}
