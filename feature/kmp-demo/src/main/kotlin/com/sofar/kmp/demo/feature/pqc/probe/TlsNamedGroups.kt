package com.sofar.kmp.demo.feature.pqc.probe

/**
 * TLS NamedGroup 码点（IANA TLS Supported Groups 注册表）
 * TLS NamedGroup code points (IANA TLS Supported Groups registry)
 */
object TlsNamedGroups {

  /** X25519MLKEM768（RFC 10024），本次调研的目标算法 */
  const val X25519_MLKEM768 = 0x11EC

  /** TLS 1.3 版本号 */
  const val TLS_1_3 = 0x0304

  /** GREASE 值形如 0x?A?A（RFC 8701） */
  private const val GREASE_MASK = 0x0F0F
  private const val GREASE_PATTERN = 0x0A0A

  private const val GROUP_SECP256R1 = 0x0017
  private const val GROUP_SECP384R1 = 0x0018
  private const val GROUP_SECP521R1 = 0x0019
  private const val GROUP_X25519 = 0x001D
  private const val GROUP_X448 = 0x001E
  private const val GROUP_FFDHE2048 = 0x0100
  private const val GROUP_FFDHE3072 = 0x0101
  private const val GROUP_MLKEM512 = 0x0200
  private const val GROUP_MLKEM768 = 0x0201
  private const val GROUP_MLKEM1024 = 0x0202
  private const val GROUP_SECP256R1_MLKEM768 = 0x11EB
  private const val GROUP_SECP384R1_MLKEM1024 = 0x11ED
  private const val GROUP_X25519_KYBER768_DRAFT00 = 0x6399

  private const val VERSION_TLS_1_0 = 0x0301
  private const val VERSION_TLS_1_1 = 0x0302
  private const val VERSION_TLS_1_2 = 0x0303

  private val NAMES = mapOf(
    GROUP_SECP256R1 to "secp256r1",
    GROUP_SECP384R1 to "secp384r1",
    GROUP_SECP521R1 to "secp521r1",
    GROUP_X25519 to "x25519",
    GROUP_X448 to "x448",
    GROUP_FFDHE2048 to "ffdhe2048",
    GROUP_FFDHE3072 to "ffdhe3072",
    GROUP_MLKEM512 to "MLKEM512",
    GROUP_MLKEM768 to "MLKEM768",
    GROUP_MLKEM1024 to "MLKEM1024",
    GROUP_SECP256R1_MLKEM768 to "SecP256r1MLKEM768",
    X25519_MLKEM768 to "X25519MLKEM768",
    GROUP_SECP384R1_MLKEM1024 to "SecP384r1MLKEM1024",
    GROUP_X25519_KYBER768_DRAFT00 to "X25519Kyber768Draft00",
  )

  private val VERSIONS = mapOf(
    VERSION_TLS_1_0 to "TLS1.0",
    VERSION_TLS_1_1 to "TLS1.1",
    VERSION_TLS_1_2 to "TLS1.2",
    TLS_1_3 to "TLS1.3",
  )

  fun isGrease(code: Int): Boolean = code and GREASE_MASK == GREASE_PATTERN

  fun groupName(code: Int): String = when {
    isGrease(code) -> "GREASE"
    else -> NAMES[code] ?: "0x%04x".format(code)
  }

  fun versionName(code: Int): String = when {
    isGrease(code) -> "GREASE"
    else -> VERSIONS[code] ?: "0x%04x".format(code)
  }
}
