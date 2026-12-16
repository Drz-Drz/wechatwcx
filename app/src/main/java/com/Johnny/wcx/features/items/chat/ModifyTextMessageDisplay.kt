package com.Johnny.wcx.features.items.chat

import android.app.Activity
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Edit
import com.Johnny.wcx.features.api.ui.WeChatMessageContextMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.utils.EditIcon
import com.Johnny.wcx.utils.android.showToast
import h.Hchat.hooks.api.core.WeChatApis
import h.Hchat.hooks.items.editmsg.EditMessageRepository
import h.Hchat.ui.miuix.EditMessageMiuixDialog

/**
 * 修改文本消息内容（长按菜单入口）。
 *
 * 旧实现用盲反射改 View 文字（第一个 CharSequence 字段 + 第一个单参 CharSequence 方法），
 * 会撕裂微信消息气泡内部的跨度/下标缓存：改短文本后下一次长按建菜单时
 * SpannableString.subSequence 越界 → 微信闪退（StringIndexOutOfBoundsException: end N, length M）。
 *
 * 现改为与「修改聊天记录」（Hchat EditMessageFeature）同一安全通道：
 * 改本地消息库 + 补写内存消息对象 + 聊天列表即时重绑（跨度缓存随重绑整体重建），
 * 带原内容备份与还原。两个菜单入口共用同一引擎，可只开一个开关去重。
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
                { msgInfo -> msgInfo.type?.isText ?: false },
                // operates on the single message's own View; can't apply to a batch
                multiSelect = WeChatMessageContextMenuApi.MultiSelectSupport.Unsupported
            ) { view, _, msgInfo ->
                val activity = view.context as? Activity
                    ?: WeChatApis.currentActivity()?.currentActivity() as? Activity
                    ?: return@MenuItem
                val context = view.context.applicationContext ?: view.context
                val editable = EditMessageRepository.editableMessage(context, msgInfo.id)
                if (editable == null || editable.msgId <= 0L) {
                    showToast(activity, "消息不可修改")
                    return@MenuItem
                }
                EditMessageMiuixDialog.show(
                    activity = activity,
                    message = editable,
                    onSave = { reply, quoted ->
                        val update = EditMessageRepository.saveWithResult(
                            context, editable.msgId, reply, quoted, msgInfo.instance, view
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
                            context, editable.msgId, msgInfo.instance, view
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
