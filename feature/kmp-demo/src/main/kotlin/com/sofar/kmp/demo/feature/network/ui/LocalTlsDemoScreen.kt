package com.sofar.kmp.demo.feature.network.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sofar.kmp.demo.core.navigation.Navigator
import com.sofar.kmp.demo.feature.network.localtls.LocalTlsTestViewModel
import com.sofar.kmp.network.tls.LocalTlsEngine

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalTlsDemoScreen(
  navigator: Navigator,
  viewModel: LocalTlsTestViewModel = viewModel(),
) {
  val log by viewModel.log.collectAsStateWithLifecycle()
  val running by viewModel.running.collectAsStateWithLifecycle()

  var ip by rememberSaveable { mutableStateOf(LocalTlsTestViewModel.DEFAULT_IP) }
  var sni by rememberSaveable { mutableStateOf(LocalTlsTestViewModel.DEFAULT_SNI) }

// 默认 SNI 不是标准主机名，默认使用 CIO
  var useCio by rememberSaveable { mutableStateOf(true) }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Local TLS & SNI 直连测试") },
        navigationIcon = {
          IconButton(onClick = { navigator.goBack() }) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "返回",
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(
          containerColor = MaterialTheme.colorScheme.primaryContainer,
          titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
      )
    }
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding)
        .verticalScroll(rememberScrollState())
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Text(
        text = "Local TLS / SNI 完整用例测试",
        style = MaterialTheme.typography.titleMedium,
      )

      OutlinedTextField(
        value = ip,
        onValueChange = { ip = it.trim() },
        label = { Text("设备 IP") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )
      OutlinedTextField(
        value = sni,
        onValueChange = { sni = it },
        label = { Text("SNI（留空表示不发送）") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = "用例 2 / 5 使用 CIO 引擎（关闭则为 OKHTTP + DNS 映射）",
          modifier = Modifier.weight(1f),
          style = MaterialTheme.typography.bodyMedium,
        )
        Switch(checked = useCio, onCheckedChange = { useCio = it })
      }
      val engineType = if (useCio) LocalTlsEngine.CIO else LocalTlsEngine.OKHTTP

      CaseButton("0. SNI 发送自测（本机回环，无需设备）", enabled = !running) {
        viewModel.probeSni(sni)
      }
      CaseButton("1. 不带 SNI（trustAll，对照）", enabled = !running) {
        viewModel.case1NoSni(ip)
      }
      CaseButton("2. 带 SNI（trustAll，$engineType）", enabled = !running) {
        viewModel.case2SdkSni(ip, sni, engineType)
      }
      CaseButton("3. 原生 SSLSocket 设置 SNI（诊断）", enabled = !running) {
        viewModel.case3RawSocketSni(ip, sni)
      }
      CaseButton("4. 裸 CIO 正式流程（不经 SDK，对照）", enabled = !running) {
        viewModel.case4RawCio(ip, sni)
      }
      CaseButton("5. 正式流程（SDK：DAC 证书 + SNI + 回调 + POST，$engineType）", enabled = !running) {
        viewModel.case5Formal(ip, sni, engineType)
      }

      HorizontalDivider()

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = if (running) "执行中..." else "测试控制台输出:",
          style = MaterialTheme.typography.labelMedium,
        )
        OutlinedButton(onClick = { viewModel.clear() }, enabled = !running) {
          Text("清空日志")
        }
      }

      Text(
        text = "判断 SNI 是否生效：对比用例 1 与用例 2 的 sha256 指纹，不同即生效。日志 Tag：LocalTlsTest",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
      )

      SelectionContainer {
        Text(
          text = log,
          modifier = Modifier.fillMaxWidth(),
          fontFamily = FontFamily.Monospace,
          fontSize = 11.sp,
        )
      }
    }
  }
}

@Composable
private fun CaseButton(text: String, enabled: Boolean, onClick: () -> Unit) {
  Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
    Text(text)
  }
}
