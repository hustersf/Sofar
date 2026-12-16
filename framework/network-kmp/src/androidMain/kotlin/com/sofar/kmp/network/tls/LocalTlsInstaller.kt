package com.sofar.kmp.network.tls

import com.sofar.kmp.network.engine.NetworkConfig
import io.ktor.client.engine.cio.CIOEngineConfig
import io.ktor.http.Url
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.net.Proxy
import java.security.SecureRandom
import javax.net.ssl.SSLContext

/**
 * 在引擎上安装 Local TLS。每个 HttpClient 创建一个实例，引擎派生的所有连接共享同一套 TLS 状态。
 *
 * 引擎由使用方通过 [LocalTlsConfig.engine] 指定（见 [com.sofar.kmp.network.selectEngineFactory]）：
 * - [LocalTlsEngine.OKHTTP]：未设置 SNI 时 URL 为 IP，Conscrypt 不发送 SNI；
 *   设置 SNI 时使用 DNS 映射（请求 host 改写为 SNI，自定义 Dns 解析回设备 IP），由系统 TLS 发送 SNI
 * - [LocalTlsEngine.CIO]：Ktor 自带 TLS，SNI 原样写入 ClientHello.server_name；URL 与 Host 头保持设备 IP
 */
internal class LocalTlsInstaller(
  private val tls: LocalTlsConfig,
  networkConfig: NetworkConfig,
) {
  private val trustAll: Boolean = networkConfig.trustAll

  /** 链校验 + 业务回调；OkHttp / CIO 共用 */
  internal val trustManager: LocalTrustManager

  /** OkHttp 路径：每个 Engine 独立的 SSLContext，TLS 会话缓存隔离 */
  private val sslContext: SSLContext by lazy {
    SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), SecureRandom()) }
  }

  /** OkHttp + SNI 的 DNS 映射；设备地址取自 baseUrl 的 host */
  private val sniMapping: SniDnsMapping? = tls.sni
    ?.takeIf { tls.engine == LocalTlsEngine.OKHTTP }
    ?.let { SniDnsMapping(deviceHost = Url(networkConfig.baseUrl).host.removeSurrounding("[", "]"), sniHost = it) }

  init {
    require(networkConfig.trustAll || networkConfig.trustedCerts.isNotEmpty()) {
      "setLocalTls requires NetworkConfig.trustedCerts or trustAll"
    }
    trustManager = LocalTrustManager(
      anchorPems = networkConfig.trustedCerts,
      trustAll = networkConfig.trustAll,
      sni = tls.sni,
      verifier = tls.verifier,
    )
  }

  /**
   * OkHttp。设置 SNI 时 OkHostnameVerifier 按 SNI 校验（URL host 已改写为 SNI）。
   */
  fun install(builder: OkHttpClient.Builder) {
    builder.sslSocketFactory(sslContext.socketFactory, trustManager)
    if (!tls.hostnameVerification || trustAll) {
      builder.hostnameVerifier { _, _ -> true }
    }
    // 否则保留 OkHttp 默认的 OkHostnameVerifier
    sniMapping?.install(builder)
  }

  /**
   * CIO（必须设置 SNI，由 [LocalTlsConfig.Builder.build] 保证）。
   * 注意：CIO 在设置 serverName 后会强制按证书 DNS SAN 校验域名（证书无 DNS SAN 时直接通过），
   * 无法关闭，[LocalTlsConfig.hostnameVerification] 在此路径下不生效；仅支持 TLS 1.2。
   */
  fun install(config: CIOEngineConfig) {
    val sni = checkNotNull(tls.sni) { "CIO path requires sni" }
    config.https {
      serverName = sni
      trustManager = this@LocalTlsInstaller.trustManager
    }
  }
}

/**
 * OkHttp 发送 SNI 的 DNS 映射：
 * - 应用拦截器把 host 为 [deviceHost] 的请求改写为 [sniHost]（OkHttp 以 URL host 作为 SNI 和 Host 头）；
 *   [sniHost] 不被 OkHttp 接受时，HttpUrl.Builder.host 在请求时抛 IllegalArgumentException
 * - 自定义 Dns 把 [sniHost] 解析回 [deviceHost]，其余域名走系统 DNS；按忽略大小写比较，不依赖 OkHttp 的规范化规则
 * - 强制直连：走代理时由代理解析域名，自定义 Dns 不生效
 *
 * 必须是应用拦截器（addInterceptor）：路由在网络拦截器之前就已确定。
 */
private class SniDnsMapping(
  private val deviceHost: String,
  private val sniHost: String,
) {
  fun install(builder: OkHttpClient.Builder) {
    builder.addInterceptor(rewriteInterceptor)
    builder.dns(dns)
    builder.proxy(Proxy.NO_PROXY)
  }

  private val rewriteInterceptor = Interceptor { chain ->
    val request = chain.request()
    if (!request.url.host.equals(deviceHost, ignoreCase = true)) return@Interceptor chain.proceed(request)
    val url = request.url.newBuilder().host(sniHost).build()
    chain.proceed(request.newBuilder().url(url).build())
  }

  private val dns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
      if (hostname.equals(sniHost, ignoreCase = true)) {
        Dns.SYSTEM.lookup(deviceHost)
      } else {
        Dns.SYSTEM.lookup(hostname)
      }
  }
}
