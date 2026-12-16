package com.sofar.kmp.network

import com.sofar.kmp.network.engine.NetworkConfig
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinClientEngineConfig
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCClass
import kotlinx.cinterop.convert
import platform.CoreFoundation.CFArrayAppendValue
import platform.CoreFoundation.CFArrayCreateMutable
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.kCFAllocatorDefault
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSURLAuthenticationMethodServerTrust
import platform.Foundation.NSURLCredential
import platform.Foundation.NSURLSessionAuthChallengeCancelAuthenticationChallenge
import platform.Foundation.NSURLSessionAuthChallengePerformDefaultHandling
import platform.Foundation.NSURLSessionAuthChallengeUseCredential
import platform.Foundation.create
import platform.Foundation.credentialForTrust
import platform.Foundation.serverTrust
import platform.Security.SecCertificateCreateWithData
import platform.Security.SecPolicyCreateSSL
import platform.Security.SecTrustEvaluateWithError
import platform.Security.SecTrustSetAnchorCertificates
import platform.Security.SecTrustSetAnchorCertificatesOnly
import platform.Security.SecTrustSetPolicies

actual fun platform() = "iOS"

/** iOS 固定使用 Darwin 引擎 */
internal actual fun selectEngineFactory(config: NetworkConfig): HttpClientEngineFactory<HttpClientEngineConfig> = Darwin

/**
 * iOS 扩展项：注册到当前 client NSURLSession 的 NSURLProtocol 子类。
 *
 * replacesCertificatePolicy 保持 false：NSURLProtocol 可能只接管部分请求，其余请求仍需 SDK 证书策略。
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class ProtocolClassExtension(val protocolClass: ObjCClass) : PlatformEngineExtension()

/** iOS：在 NetworkConfig.build() 时校验扩展项，只接受 [ProtocolClassExtension] */
internal actual fun validatePlatformExtensions(config: NetworkConfig) {
  val unsupported = config.platformExtensions.filterNot { it is ProtocolClassExtension }
  require(unsupported.isEmpty()) {
    "Unsupported platform extensions on iOS: ${unsupported.map { it::class.simpleName }}"
  }
}

/**
 * iOS：汇总所有 protocol class（去重，保持注册顺序），只配置当前 Darwin client 自己的 NSURLSession。
 * 自定义类插在 session 默认 protocolClasses 之前，不接管的请求仍由系统协议处理。
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
@Suppress("UNCHECKED_CAST")
internal actual fun HttpClientConfig<*>.applyPlatformExtensions(config: NetworkConfig) {
  val protocolClasses = config.platformExtensions
    .filterIsInstance<ProtocolClassExtension>()
    .map { it.protocolClass }
    .distinct()
  if (protocolClasses.isEmpty()) return

  // 不能用 `this as? HttpClientConfig<DarwinClientEngineConfig>`：泛型擦除使强转恒成功，需按实际配置对象判断
  (this as HttpClientConfig<HttpClientEngineConfig>).engine {
    val darwin = this as? DarwinClientEngineConfig
      ?: error("iOS protocol-class registration requires the Darwin engine, got ${this::class.simpleName}")
    check(darwin.preconfiguredSession == null) {
      "Cannot apply iOS protocol-class registration to a preconfigured NSURLSession: " +
          "a preconfigured session bypasses per-client protocol injection."
    }
    darwin.configureSession {
      this.protocolClasses = protocolClasses + (this.protocolClasses ?: emptyList<Any?>())
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
@Suppress("UNCHECKED_CAST")
actual fun HttpClientConfig<*>.configureTrustAll() {
  (this as? HttpClientConfig<DarwinClientEngineConfig>)?.engine {
    handleChallenge { session, task, challenge, completionHandler ->
      val serverTrust = challenge.protectionSpace.serverTrust
      if (challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust && serverTrust != null) {
        // 核心逻辑：直接使用服务器提供的信任对象创建凭据，从而信任该连接
        val credential = NSURLCredential.credentialForTrust(serverTrust)
        completionHandler(NSURLSessionAuthChallengeUseCredential.convert(), credential)
      } else {
        completionHandler(NSURLSessionAuthChallengePerformDefaultHandling.convert(), null)
      }
    }
  }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
@Suppress("UNCHECKED_CAST")
actual fun HttpClientConfig<*>.configureCustomCertificate(pemContents: List<String>) {
  // 在外部预先清洗和解析证书，避免在 handleChallenge 回调中重复解析提高性能
  val anchorCerts = pemContents.mapNotNull { pemContent ->
    val base64String = pemContent
      .replace("-----BEGIN CERTIFICATE-----", "")
      .replace("-----END CERTIFICATE-----", "")
      .replace("\n", "")
      .replace("\r", "")
      .trim()

    val localCertData = NSData.create(base64EncodedString = base64String, options = 0u)
    localCertData?.let {
      SecCertificateCreateWithData(null, it.toCFDataRef())
    }
  }

  (this as? HttpClientConfig<DarwinClientEngineConfig>)?.engine {
    handleChallenge { _, _, challenge, completionHandler ->
      val serverTrust = challenge.protectionSpace.serverTrust
      val authMethod = challenge.protectionSpace.authenticationMethod

      val isServerTrust = authMethod == NSURLAuthenticationMethodServerTrust
      val canEvaluate = isServerTrust && serverTrust != null && anchorCerts.isNotEmpty()

      if (canEvaluate) {
        // 忽略域名/IP 匹配
        val policy = SecPolicyCreateSSL(true, null)
        SecTrustSetPolicies(serverTrust, policy)

        val anchors = CFArrayCreateMutable(kCFAllocatorDefault, 0, null)
        anchorCerts.forEach { cert ->
          CFArrayAppendValue(anchors, cert)
        }

        SecTrustSetAnchorCertificates(serverTrust, anchors)
        SecTrustSetAnchorCertificatesOnly(serverTrust, true)

        if (SecTrustEvaluateWithError(serverTrust, null)) {
          val credential = NSURLCredential.credentialForTrust(serverTrust!!)
          completionHandler(NSURLSessionAuthChallengeUseCredential.convert(), credential)
        } else {
          completionHandler(NSURLSessionAuthChallengeCancelAuthenticationChallenge.convert(), null)
        }
      } else {
        completionHandler(NSURLSessionAuthChallengePerformDefaultHandling.convert(), null)
      }
    }
  }
}

@OptIn(ExperimentalForeignApi::class)
fun NSData.toCFDataRef(): CFDataRef {
  // 将 NSData 转换为 CFDataRef 并增加引用计数
  return CFBridgingRetain(this) as CFDataRef
}
