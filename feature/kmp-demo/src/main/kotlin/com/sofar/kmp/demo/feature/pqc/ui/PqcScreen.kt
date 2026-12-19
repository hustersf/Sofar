package com.sofar.kmp.demo.feature.pqc.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sofar.kmp.demo.feature.pqc.vm.PqcViewModel

@Composable
fun PqcScreen(viewModel: PqcViewModel = viewModel()) {
  val context = LocalContext.current
  val log by viewModel.log.collectAsStateWithLifecycle()
  val running by viewModel.running.collectAsStateWithLifecycle()

  Column(
    modifier = Modifier
      .fillMaxSize()
      .verticalScroll(rememberScrollState())
      .padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(text = "PQC（X25519MLKEM768）验证", style = MaterialTheme.typography.titleMedium)

    ActionButton("1. 环境信息", enabled = !running) { viewModel.showEnvironment(context) }
    ActionButton("2. 本地 ClientHello 探测（离线）", enabled = !running) { viewModel.probeLocal() }
    ActionButton("3. 远端协商验证（Cloudflare kex）", enabled = !running) { viewModel.probeRemote() }
    OutlinedButton(onClick = { viewModel.clear() }, enabled = !running) {
      Text("清空日志")
    }

    Text(
      text = if (running) "执行中..." else "2 看客户端能力（是否声明/携带），3 看实际协商结果。日志 tag：PqcTest",
      style = MaterialTheme.typography.bodySmall,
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

@Composable
private fun ActionButton(text: String, enabled: Boolean, onClick: () -> Unit) {
  Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
    Text(text)
  }
}
