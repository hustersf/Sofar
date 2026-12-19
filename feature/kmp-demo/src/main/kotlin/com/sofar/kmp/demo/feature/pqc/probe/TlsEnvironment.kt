package com.sofar.kmp.demo.feature.pqc.probe

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.conscrypt.Conscrypt
import java.security.Security
import javax.net.ssl.SSLContext

/**
 * 采集与 TLS 相关的系统环境信息，写入调研文档的「测试环境」
 * Collects TLS-related environment info for the "test environment" section of the doc
 */
object TlsEnvironment {

  /** Conscrypt Mainline 模块可能的包名（AOSP / GMS 设备） */
  private val CONSCRYPT_APEX = listOf("com.google.android.conscrypt", "com.android.conscrypt")

  private const val TOP_PROVIDER_COUNT = 3

  fun describe(context: Context): String = buildString {
    appendLine("Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}，codename=${Build.VERSION.CODENAME}）")
    appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL}；fingerprint=${Build.FINGERPRINT}")
    appendLine("App targetSdk：${context.applicationInfo.targetSdkVersion}")
    appendLine("Conscrypt Mainline 模块：${conscryptModuleVersion(context)}")
    appendLine("Security Provider 前 $TOP_PROVIDER_COUNT 位：${Security.getProviders().take(TOP_PROVIDER_COUNT).joinToString { it.name }}")

    val params = SSLContext.getDefault().defaultSSLParameters
    appendLine("系统默认 enabledProtocols：${params.protocols.joinToString()}")
    appendLine("系统 SSLParameters.getNamedGroups：${PqcClients.readNamedGroups(params) ?: "API 不存在"}")

    val v = Conscrypt.version()
    appendLine("独立 Conscrypt：${v.major()}.${v.minor()}.${v.patch()}")
  }

  private fun conscryptModuleVersion(context: Context): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "API < 29，无 Mainline 模块（随系统 ROM）"
    val pm = context.packageManager
    for (name in CONSCRYPT_APEX) {
      val info = runCatching { pm.getPackageInfo(name, PackageManager.MATCH_APEX) }.getOrNull() ?: continue
      return "$name versionCode=${info.longVersionCode}"
    }
    return "未查询到（可能为模拟器镜像或包名不同）"
  }
}
