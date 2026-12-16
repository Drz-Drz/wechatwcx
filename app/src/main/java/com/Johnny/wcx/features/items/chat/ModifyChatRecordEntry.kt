package com.Johnny.wcx.features.items.chat

import androidx.activity.ComponentActivity
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.utils.WeLogger
import com.Johnny.wcx.utils.android.showToast

/**
 * 修改聊天记录（入口）。
 *
 * 实现复用 Hchat 的 EditMessageFeature（长按文本/引用/转账消息修改本地聊天记录，
 * 转账消息弹「修改转账金额」，改前备份原内容、可还原），本类只负责打开设置页。
 * 该 Feature 由 [com.Johnny.wcx.features.hchat.HchatBootstrap] 安装。
 */
@Feature(
    name = "修改聊天记录",
    categories = ["聊天"],
    description = "长按转账/引用/文本消息修改本地记录，转账金额可改可恢复"
)
object ModifyChatRecordEntry : ClickableFeature() {

    private const val TAG = "ModifyChatRecordEntry"

    /** Hchat 的平台侧 id（EditMessageFeature.ID）。 */
    private const val FEATURE_ID = "edit_message"

    override fun onClick(context: ComponentActivity) {
        val shown = runCatching {
            h.Hchat.ui.SettingsUI.showFeature(context, FEATURE_ID)
        }.onFailure {
            WeLogger.e(TAG, "打开修改聊天记录设置页失败", it)
        }.getOrDefault(false)

        if (!shown) {
            WeLogger.w(TAG, "SettingsUI.showFeature 返回 false（provider 未注册或引导未完成）")
            showToast("设置页未就绪，请稍后重试")
        }
    }
}
