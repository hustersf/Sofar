package com.sofar.kmp.demo.feature.cache.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sofar.kmp.demo.feature.cache.service.CacheDemoInitializer
import com.sofar.kmp.demo.feature.cache.vm.CacheDemoViewModel
import com.sofar.kmp.demo.feature.cache.vm.CacheEmission
import com.sofar.kmp.network.cache.core.policy.LoadPolicy

@Composable
fun CacheDemoScreen() {
  // NetworkCache 必须在请求前初始化（重复调用会被忽略）
  val context = LocalContext.current
  remember { CacheDemoInitializer.init(context.applicationContext) }

  CacheDemoContent()
}

@Composable
private fun CacheDemoContent(
  viewModel: CacheDemoViewModel = viewModel()
) {
  val logs by viewModel.logs.collectAsStateWithLifecycle()
  val emissions by viewModel.emissions.collectAsStateWithLifecycle()
  val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
  val listState = rememberLazyListState()

  // 自动滚动到底部
  LaunchedEffect(logs.size) {
    if (logs.isNotEmpty()) {
      listState.animateScrollToItem(logs.size - 1)
    }
  }

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    bottomBar = {
      BottomActionButtons(
        onPolicyClick = { viewModel.request(it) },
        onClearClick = { viewModel.clearCache() }
      )
    }
  ) { innerPadding ->
    Column(
      modifier = Modifier
        .padding(innerPadding)
        .fillMaxSize()
        .padding(horizontal = 16.dp)
    ) {
      Text(
        text = "KMP Network Cache Demo",
        style = MaterialTheme.typography.headlineSmall,
        modifier = Modifier.padding(vertical = 12.dp)
      )

      // 1. 结果展示区域
      ResultDisplayCard(emissions = emissions, errorMessage = errorMessage)

      Spacer(modifier = Modifier.height(16.dp))

      // 2. 日志打印区域
      ConsoleLogList(logs = logs, listState = listState)
    }
  }
}

@Composable
private fun BottomActionButtons(
  onPolicyClick: (LoadPolicy) -> Unit,
  onClearClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  Column(
    modifier = modifier
      .fillMaxWidth()
      .padding(16.dp)
  ) {
    Button(
      onClick = { onPolicyClick(LoadPolicy.CACHE_THEN_NETWORK) },
      modifier = Modifier.fillMaxWidth()
    ) {
      Text(text = "CACHE_THEN_NETWORK", fontSize = 12.sp)
    }
    Spacer(modifier = Modifier.height(8.dp))
    Row(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Button(
        onClick = { onPolicyClick(LoadPolicy.NETWORK_ONLY) },
        modifier = Modifier.weight(1f)
      ) {
        Text(text = "NETWORK_ONLY", fontSize = 12.sp)
      }
      Button(
        onClick = { onPolicyClick(LoadPolicy.CACHE_ONLY) },
        modifier = Modifier.weight(1f)
      ) {
        Text(text = "CACHE_ONLY", fontSize = 12.sp)
      }
    }
    Spacer(modifier = Modifier.height(8.dp))
    OutlinedButton(onClick = onClearClick, modifier = Modifier.fillMaxWidth()) {
      Text(text = "Clear All Cache", fontSize = 12.sp)
    }
  }
}

@Composable
private fun ResultDisplayCard(
  emissions: List<CacheEmission>,
  errorMessage: String?,
  modifier: Modifier = Modifier
) {
  Card(
    modifier = modifier
      .fillMaxWidth()
      .height(120.dp),
    colors = CardDefaults.cardColors(
      containerColor = MaterialTheme.colorScheme.surfaceVariant
    )
  ) {
    Column(modifier = Modifier.padding(12.dp)) {
      Text(text = "Emissions:", style = MaterialTheme.typography.labelMedium)
      if (emissions.isEmpty() && errorMessage == null) {
        Text(text = "No data yet", color = Color.Gray)
      }
      emissions.forEach { emission ->
        Text(
          text = "#${emission.index} [${emission.source}] ${emission.uuid.take(8)}… " +
              "${emission.costMs}ms",
          color = if (emission.source == "cache") {
            MaterialTheme.colorScheme.tertiary
          } else {
            MaterialTheme.colorScheme.primary
          }
        )
      }
      if (errorMessage != null) {
        Text(text = errorMessage, color = MaterialTheme.colorScheme.error)
      }
    }
  }
}

@Composable
private fun ConsoleLogList(
  logs: List<String>,
  listState: LazyListState,
  modifier: Modifier = Modifier
) {
  Column(modifier = modifier) {
    Text(text = "Console Logs:", style = MaterialTheme.typography.labelMedium)
    LazyColumn(
      state = listState,
      modifier = Modifier
        .fillMaxWidth()
        .weight(1f)
        .background(Color.Black.copy(alpha = 0.05f))
        .padding(8.dp)
    ) {
      items(logs) { log ->
        val isError = log.contains("catch") || log.contains("error")
        Text(
          text = log,
          fontSize = 12.sp,
          fontFamily = FontFamily.Monospace,
          color = if (isError) Color.Red else Color.Unspecified
        )
      }
    }
  }
}
