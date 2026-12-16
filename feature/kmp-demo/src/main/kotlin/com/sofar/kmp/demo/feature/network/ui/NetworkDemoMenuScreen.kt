package com.sofar.kmp.demo.feature.network.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import com.sofar.kmp.demo.core.navigation.Navigator
import com.sofar.kmp.demo.feature.network.navigation.LocalTlsDemoNavKey
import com.sofar.kmp.demo.feature.network.navigation.NetworkApiDemoNavKey

data class NetworkDemoItem(
  val title: String,
  val description: String,
  val destination: NavKey,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkDemoMenuScreen(navigator: Navigator) {
  val items = listOf(
    NetworkDemoItem(
      title = "按钮1：常规 API 请求演示",
      description = "演示基于 OpenApiClient 的 WanAndroid GET 与 HttpBin POST 请求",
      destination = NetworkApiDemoNavKey,
    ),
    NetworkDemoItem(
      title = "按钮2：Local TLS & SNI 直连测试",
      description = "演示基于 setLocalTls 的 SNI 发送、双引擎(OkHttp/CIO)切换与自定义 TrustManager 校验",
      destination = LocalTlsDemoNavKey,
    )
  )

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("network-ktor 演示菜单") },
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
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(innerPadding),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      items(items) { item ->
        Card(
          modifier = Modifier
            .fillMaxWidth()
            .clickable { navigator.navigate(item.destination) },
          colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
          ),
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Spacer(modifier = Modifier.height(4.dp))
              Text(
                text = item.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
              )
            }
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowForward,
              contentDescription = "进入演示",
              tint = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }
    }
  }
}
