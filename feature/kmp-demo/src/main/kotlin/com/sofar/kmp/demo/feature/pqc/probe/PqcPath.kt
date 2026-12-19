package com.sofar.kmp.demo.feature.pqc.probe

/**
 * 待验证的 TLS 链路，与调研文档「Demo 验证」章节一一对应
 * TLS paths under test, mapped 1:1 to the "Demo" section of the research doc
 */
enum class PqcPath(val label: String, val desc: String) {
  OKHTTP_DEFAULT(
    "A1 OkHttp 默认",
    "系统 Conscrypt；等同网络库未配证书时的链路",
  ),
  OKHTTP_COMPAT_FACTORY(
    "A2 OkHttp + SSLSocketFactoryCompat 等效包装",
    "系统 Conscrypt；模拟 CloudSSLSocketFactory（enabledProtocols = 全部非 SSL 协议）",
  ),
  KMP_DEFAULT(
    "B1 kmp-network 默认",
    "NetworkEngine → Ktor OkHttp 引擎 → 系统 Conscrypt",
  ),
  KMP_TRUST_ALL(
    "B2 kmp-network trustAll",
    "NetworkEngine + setTrustAll(true) → SSLContext.getInstance(\"SSL\")",
  ),
  KTOR_CIO(
    "B3 Ktor CIO",
    "Ktor 自带 TLS；network-kmp LocalTlsEngine.CIO 的底层",
  ),
  SYSTEM_NAMED_GROUPS(
    "C1 系统 SSLSocket + setNamedGroups（opt-in）",
    "反射调用 SSLParameters.setNamedGroups(X25519MLKEM768, …)，验证系统是否提供显式开启入口",
  ),
  CONSCRYPT_BUNDLED(
    "C2 独立打包 Conscrypt",
    "org.conscrypt:conscrypt-android（2.7.0 起默认 X25519MLKEM768），不安装为全局 Provider",
  ),
}
