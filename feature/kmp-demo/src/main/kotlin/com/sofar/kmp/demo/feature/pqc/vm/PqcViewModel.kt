package com.sofar.kmp.demo.feature.pqc.vm

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sofar.kmp.demo.feature.pqc.probe.LocalProbeResult
import com.sofar.kmp.demo.feature.pqc.probe.PqcClients
import com.sofar.kmp.demo.feature.pqc.probe.PqcPath
import com.sofar.kmp.demo.feature.pqc.probe.PqcProber
import com.sofar.kmp.demo.feature.pqc.probe.RemoteProbeResult
import com.sofar.kmp.demo.feature.pqc.probe.TlsEnvironment
import com.sofar.kmp.demo.feature.pqc.probe.TlsNamedGroups
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * PQC（X25519MLKEM768）验证页
 *
 * 1. 环境信息：系统版本、Conscrypt 模块版本、默认协议
 * 2. 本地 ClientHello 探测：各链路是否声明 / 携带 X25519MLKEM768（离线）
 * 3. 远端协商验证：Cloudflare trace 回显的 kex（实际协商结果）
 * 日志 tag：PqcTest
 */
class PqcViewModel : ViewModel() {

  private val _log = MutableStateFlow(INITIAL_LOG)
  val log: StateFlow<String> = _log.asStateFlow()

  private val _running = MutableStateFlow(false)
  val running: StateFlow<Boolean> = _running.asStateFlow()

  private val prober = PqcProber(PqcClients())

  fun clear() {
    _log.value = ""
  }

  fun showEnvironment(context: Context) = run("环境信息") {
    val appContext = context.applicationContext
    append(withContext(Dispatchers.IO) { TlsEnvironment.describe(appContext) })
  }

  fun probeLocal() = run("本地 ClientHello 探测（127.0.0.1，离线）") {
    val results = PqcPath.entries.associateWith { prober.probeLocal(it).also { r -> append(formatLocal(r)) } }
    append(formatSummary(results))
  }

  fun probeRemote() = run("远端协商验证（${PqcProber.TRACE_URL}）") {
    PqcPath.entries.forEach { append(formatRemote(prober.probeRemote(it))) }
  }

  private fun formatLocal(r: LocalProbeResult): String = buildString {
    appendLine("■ ${r.path.label}")
    appendLine("  ${r.path.desc}")
    val info = r.info
    if (info == null) {
      appendLine("  ✗ ${r.error}")
      return@buildString
    }
    val verdict = when {
      info.sendsPqcKeyShare -> "✅ 声明并携带 X25519MLKEM768 key_share"
      info.offersPqc -> "⚠️ 声明 X25519MLKEM768，但首包未携带 key_share（需 HRR 多一个往返）"
      info.offersTls13 -> "❌ 支持 TLS 1.3，但未声明 X25519MLKEM768"
      else -> "❌ 未声明 TLS 1.3（不可能协商 PQC）"
    }
    appendLine("  $verdict")
    appendLine("  ClientHello 记录大小：${info.recordSize} B")
    appendLine("  supported_versions：${info.supportedVersions.joinToString { TlsNamedGroups.versionName(it) }.ifEmpty { "无" }}")
    appendLine("  supported_groups：${info.supportedGroups.joinToString { TlsNamedGroups.groupName(it) }}")
    appendLine("  key_share：${info.keyShares.joinToString { "${TlsNamedGroups.groupName(it.first)}(${it.second}B)" }.ifEmpty { "无" }}")
  }

  private fun formatSummary(results: Map<PqcPath, LocalProbeResult>): String = buildString {
    fun offersPqc(path: PqcPath) = results[path]?.info?.offersPqc == true
    fun offersTls13(path: PqcPath) = results[path]?.info?.offersTls13 == true
    fun yesNo(value: Boolean) = if (value) "是" else "否"

    val defaultOn = offersPqc(PqcPath.OKHTTP_DEFAULT)
    val supported = defaultOn || offersPqc(PqcPath.SYSTEM_NAMED_GROUPS)
    appendLine("========== 汇总（基于本地探测） ==========")
    appendLine("系统 TLS 1.3：${yesNo(offersTls13(PqcPath.OKHTTP_DEFAULT))}")
    appendLine("系统支持 X25519MLKEM768：${yesNo(supported)}")
    appendLine("系统默认开启 X25519MLKEM768：${yesNo(defaultOn)}" + if (supported && !defaultOn) "（需代码调用 setNamedGroups 开启）" else "")
    val libPaths = listOf(PqcPath.OKHTTP_COMPAT_FACTORY, PqcPath.KMP_DEFAULT, PqcPath.KMP_TRUST_ALL)
    val libsKeep = libPaths.joinToString("，") { path ->
      val same = offersPqc(path) == defaultOn && offersTls13(path) == offersTls13(PqcPath.OKHTTP_DEFAULT)
      "${path.label.substringBefore(' ')} ${yesNo(same)}"
    }
    appendLine("平台库保留系统默认值：$libsKeep")
    appendLine("Ktor CIO 支持 TLS 1.3：${yesNo(offersTls13(PqcPath.KTOR_CIO))}")
    appendLine("独立 Conscrypt 声明 X25519MLKEM768：${yesNo(offersPqc(PqcPath.CONSCRYPT_BUNDLED))}")
    appendLine("注：本地探测只反映客户端能力，实际协商结果以远端验证为准")
  }

  private fun formatRemote(r: RemoteProbeResult): String = buildString {
    appendLine("■ ${r.path.label}")
    if (r.error != null) {
      appendLine("  ✗ ${r.error}（${r.elapsedMs} ms）")
      return@buildString
    }
    val mark = if (r.kex.equals("X25519MLKEM768", ignoreCase = true)) "✅" else "❌"
    appendLine("  $mark kex=${r.kex ?: "未返回"}，tls=${r.tls ?: "未返回"}，冷启动耗时 ${r.elapsedMs} ms")
    r.clientNote?.let { appendLine("  $it") }
  }

  private fun append(text: String) {
    Log.i(TAG, text)
    val current = if (_log.value == INITIAL_LOG) "" else _log.value
    _log.value = current + text + "\n"
  }

  private fun run(title: String, block: suspend () -> Unit) {
    if (_running.value) return
    viewModelScope.launch {
      _running.value = true
      append("========== $title ==========")
      runCatching { block() }.onFailure { append("执行失败：${it::class.simpleName}: ${it.message}") }
      _running.value = false
    }
  }

  private companion object {
    const val TAG = "PqcTest"
    const val INITIAL_LOG = "等待测试..."
  }
}
