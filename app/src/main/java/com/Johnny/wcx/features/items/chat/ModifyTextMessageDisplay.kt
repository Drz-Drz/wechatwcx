package com.Johnny.wcx.features.items.chat

import android.app.Activity
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Edit
import com.Johnny.wcx.features.api.core.models.MessageType
import com.Johnny.wcx.features.api.ui.WeChatMessageContextMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.utils.EditIcon
import com.Johnny.wcx.utils.android.showToast
import h.Hchat.hooks.items.editmsg.EditMessageRepository
import h.Hchat.ui.miuix.EditMessageMiuixDialog

/**
 * 「修改内容」菜单项。
 *
 * 历史实现是盲反射（“第一个 CharSequence 字段 + 第一个单参 CharSequence 方法”）直接改
 * View 文字缓存：显示层生效，但微信内部的跨度/截取下标缓存不跟着更新，改后文本长度一变、
 * 再次长按消息建菜单就 StringIndexOutOfBoundsException 闪退（8.0.80 实测栈：
 * SpannableString.subSequence → ev5.c0.l → ev5.q.onLongClick）。
 *
 * 现改为走 Hchat EditMessageRepository 的安全落库通道（与「修改[H] 修改聊天记录」同引擎）：
 * 改的是本地消息库 + 微信原生消息对象，微信从新内容重建全部内部缓存，机制上不会再撕裂；
 * 且改前自动备份原内容、弹窗内可一键还原。
 */
@Feature(name = "修改文本消息显示", categories = ["聊天"], description = "向消息长按菜单添加菜单项, 修改本地消息内容（安全落库, 可还原）")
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
                // 与「修改聊天记录」同范围：文本 / 引用（isText 含 QUOTE）/ 转账
                { msgInfo -> msgInfo.type?.isText == true || msgInfo.type == MessageType.TRANSFER },
                // operates on the single message's own View; can't apply to a batch
                multiSelect = WeChatMessageContextMenuApi.MultiSelectSupport.Unsupported
            ) { view, chatting, msgInfo ->
                val context = view.context
                val activity = (context as? Activity)
                    ?: runCatching { chatting.activity }.getOrNull()
                if (activity == null || activity.isFinishing) {
                    showToast("无法获取当前页面")
                    return@MenuItem
                }
                val editable = EditMessageRepository.editableMessage(context, msgInfo.id)
                if (editable == null) {
                    showToast(activity, "消息不可修改")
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
                            activity,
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
                            activity,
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
}
