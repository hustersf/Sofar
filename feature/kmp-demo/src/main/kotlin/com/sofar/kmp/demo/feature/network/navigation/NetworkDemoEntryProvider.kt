package com.sofar.kmp.demo.feature.network.navigation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.sofar.kmp.demo.core.navigation.Navigator
import com.sofar.kmp.demo.feature.network.ui.LocalTlsDemoScreen
import com.sofar.kmp.demo.feature.network.ui.NetworkDemoMenuScreen
import com.sofar.kmp.demo.feature.network.ui.NetworkDemoScreen

fun EntryProviderScope<NavKey>.networkEntry(navigator: Navigator) {
  // 二级页面菜单 (network-ktor 入口)
  entry<NetworkDemoNavKey> {
    NetworkDemoMenuScreen(navigator)
  }
// 按钮1：常规 API 请求演示 (GET/POST)
  entry<NetworkApiDemoNavKey> {
    NetworkDemoScreen(navigator)
  }
// 按钮2：Local TLS & SNI 直连测试
  entry<LocalTlsDemoNavKey> {
    LocalTlsDemoScreen(navigator)
  }
}
