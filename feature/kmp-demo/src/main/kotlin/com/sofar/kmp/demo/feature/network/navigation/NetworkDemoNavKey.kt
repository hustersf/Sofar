package com.sofar.kmp.demo.feature.network.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** network-ktor 功能演示入口菜单 */
@Serializable
object NetworkDemoNavKey : NavKey

/** 按钮1：基础 API 请求演示 (GET/POST) */
@Serializable
object NetworkApiDemoNavKey : NavKey

/** 按钮2：Local TLS & SNI 直连测试 */
@Serializable
object LocalTlsDemoNavKey : NavKey
