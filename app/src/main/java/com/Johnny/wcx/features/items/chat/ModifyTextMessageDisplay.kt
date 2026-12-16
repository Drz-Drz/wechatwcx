package com.Johnny.wcx.features.items.chat

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Edit
import com.Johnny.wcx.features.api.ui.WeChatMessageContextMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.utils.EditIcon
import com.Johnny.wcx.utils.android.showToast
import h.Hchat.hooks.items.editmsg.EditMessageRepository
import h.Hchat.ui.miuix.EditMessageMiuixDialog

/**
 * 修改文本消息显示。
 *
 * 历史：旧实现用盲反射（“第一个 CharSequence 字段 + 第一个单参 CharSequence 方法”）
 * 直接改消息气泡 View 的文字缓存，会撕裂微信内部的跨度/截取下标缓存——当新文本
 * 比原文短时，下次长按消息建菜单做 subSequence(0, 旧下标) 直接
 * StringIndexOutOfBoundsException 闪退（见 ev5.c0.l / SpannableString.subSequence）。
 *
 * 现实现：写入本地消息库（复用 Hchat 的 EditMessageRepository，带原内容备份/还原），
 * 由微信从新内容重建全部缓存，与「修改[H] 修改聊天记录」同一安全通道。
 */
@Feature(name = "修改文本消息显示", categories = ["聊天"], description = "向消息长按菜单添加菜单项, 修改本地消息内容（安全落库, 支持还原）")
object ModifyTextMessageDisplay : SwitchFeature(),
    WeChatMessageContextMenuApi.IMenuItemsProvider {

    override fun onEnable() {
        WeChatMessageContextMenuApi.addProvider(this)
    }

    override fun onDisable() {
        WeChatMessageContextMenuApi.removeProvider(this)
    }

    override fun getMenuItems(): List<WeChatMessageContextMenuApi.MenuItem> {
        return listOf(
            WeChatMessageContextMenuApi.MenuItem(
                777002,
                "修改内容",
                EditIcon,
                MaterialSymbols.Outlined.Edit,
                { msgInfo -> msgInfo.type?.isText ?: false },
                // operates on the single message's own View; can't apply to a batch
                multiSelect = WeChatMessageContextMenuApi.MultiSelectSupport.Unsupported
            ) { view, _, msgInfo ->
                val context = view.context
                val activity = findActivity(context) ?: return@MenuItem
                val editable = EditMessageRepository.editableMessage(context, msgInfo.id)
                if (editable == null) {
                    showToast(context, "消息不可修改")
                    return@MenuItem
                }
                EditMessageMiuixDialog.show(
                    activity = activity,
                    message = editable,
                    onSave = { reply, quoted ->
                        val update = EditMessageRepository.saveWithResult(
                            context,
                            editable.msgId,
                            reply,
                            quoted,
                            msgInfo.instance
                        )
                        showToast(
                            context,
                            when {
                                !update.success -> "修改失败"
                                update.requiresReload -> "已修改，退出重进聊天后生效"
                                else -> "已修改"
                            }
                        )
                        update.success
                    },
                    onRestore = {
                        val update = EditMessageRepository.restoreWithResult(
                            context,
                            editable.msgId,
                            msgInfo.instance
                        )
                        showToast(
                            context,
                            when {
                                !update.success -> "没有可恢复内容"
                                update.requiresReload -> "已恢复，退出重进聊天后生效"
                                else -> "已恢复"
                            }
                        )
                        update.success
                    }
                )
            }
        )
    }

    private fun findActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }
}
