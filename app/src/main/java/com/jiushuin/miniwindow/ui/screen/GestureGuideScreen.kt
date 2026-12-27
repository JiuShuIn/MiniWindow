package com.jiushuin.miniwindow.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import blur.compose.BlurPageList
import blur.compose.SettingInfoRow
import blur.compose.SettingsDivider
import blur.compose.SettingsGroup
import blur.compose.SettingsSubPageScaffold

@Composable
fun GestureGuideScreen(onBack: () -> Unit) {
    SettingsSubPageScaffold(
        title = "手势说明",
        onNavigateBack = onBack
    ) { insets ->
        BlurPageList(insets) {
            item("launch") {
                SettingsGroup("唤起方式") {
                    SettingInfoRow("上滑手势", "底部上滑悬停进入小窗")
                    SettingsDivider(insetStart = 16.dp)
                    SettingInfoRow("全局侧边栏", "可选开启，从屏幕边缘呼出")
                }
            }
            item("window") {
                SettingsGroup("窗口操控") {
                    SettingInfoRow("移动小窗", "拖动顶部三点控制区")
                    SettingsDivider(insetStart = 16.dp)
                    SettingInfoRow("顶栏菜单", "放大 · 迷你 · 关闭 · 旋转")
                    SettingsDivider(insetStart = 16.dp)
                    SettingInfoRow("快捷全屏", "拖至最顶部继续上滑")
                    SettingsDivider(insetStart = 16.dp)
                    SettingInfoRow("后台关闭", "拖至最底部继续下滑")
                }
            }
            item("resize") {
                SettingsGroup("多态与贴边") {
                    SettingInfoRow("缩放尺寸", "拖动底部两侧圆角提手")
                    SettingsDivider(insetStart = 16.dp)
                    SettingInfoRow("切换迷你窗", "缩放至最小自动收敛")
                    SettingsDivider(insetStart = 16.dp)
                    SettingInfoRow("多窗避让", "迷你窗自动错开排布")
                    SettingsDivider(insetStart = 16.dp)
                    SettingInfoRow("贴边合并", "推至屏幕边缘合为单一提手")
                }
            }
        }
    }
}
