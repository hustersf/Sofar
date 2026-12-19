package com.sofar.kmp.demo.feature.pqc.navigation

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.sofar.kmp.demo.core.navigation.Navigator
import com.sofar.kmp.demo.feature.pqc.ui.PqcScreen

/**
 * PQC 验证页的入口注册逻辑。
 */
fun EntryProviderScope<NavKey>.pqcEntry(navigator: Navigator) {
  entry<PqcDemoNavKey> {
    PqcScreen()
  }
}
