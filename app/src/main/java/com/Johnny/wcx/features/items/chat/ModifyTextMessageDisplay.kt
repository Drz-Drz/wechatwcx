package com.Johnny.wcx.features.items.chat

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.outlined.Edit
import com.Johnny.wcx.features.api.ui.WeChatMessageContextMenuApi
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.features.core.SwitchFeature
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.EditIcon
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.android.showToast

/**
 * 「修改内容」菜单项 —— 纯显示层修改（不落库，列表重绑/刷新后自然还原）。
 *
 * 历史实现盲反射（“第一个 CharSequence 字段 + 第一个单参 CharSequence 方法”）写
 * 消息气泡的内部文字缓存：显示生效，但微信配套的跨度/截取下标缓存不跟着更新，
 * 改后文本长度一变、再次长按建菜单 subSequence 越界闪退（8.0.80 实测栈：
 * SpannableString.subSequence → ev5.c0.l → ev5.q.onLongClick）。
 *
 * 安全化原则：只对**显示文本的 TextView** 调公开 setText（框架自己维护 mText/
 * mTransformed/布局等全部配套状态），绝不触碰消息对象/气泡容器的缓存字段——
 * 微信内部状态零撕裂，长按不会再越界。文本控件找不到时提示并放弃，不做盲反射兜底。
 *
 * 需要持久修改（文本/引用/转账金额，带备份还原）请用「修改聊天记录」的修改[H]。
 */
@Feature(name = "修改文本消息显示", categories = ["聊天"], description = "向消息长按菜单添加菜单项, 仅修改消息显示内容（不落库, 刷新后还原）")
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
            ) { view, _, _ ->
                val target = findMessageTextView(view)
                if (target == null) {
                    showToast("未找到可修改的文本控件")
                    return@MenuItem
                }
                val original: CharSequence = target.text ?: ""
                showComposeDialog(view.context) {
                    var input by remember { mutableStateOf(original.toString()) }

                    AlertDialogContent(
                        title = { Text("修改消息显示") },
                        text = {
                            TextField(
                                value = input,
                                onValueChange = { input = it },
                                label = { Text("显示内容（仅本次显示，刷新后还原）") })
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                val newText: CharSequence =
                                    if (original is Spanned) SpannableStringBuilder(input) else input
                                val ok = runCatching { target.text = newText }
                                    .isSuccess
                                if (!ok) showToast("修改失败")
                                onDismiss()
                            }) {
                                Text("确定")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { onDismiss() }) {
                                Text("取消")
                            }
                        })
                }
            }
        )
    }

    /** 定位气泡内真正渲染消息文本的 TextView：优先有文字的，其次任意 TextView；找不到返回 null。 */
    private fun findMessageTextView(root: View): TextView? {
        var fallback: TextView? = null
        val queue = ArrayDeque<View>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current is TextView) {
                if (!current.text.isNullOrEmpty()) return current
                if (fallback == null) fallback = current
            }
            if (current is ViewGroup) {
                for (i in 0 until current.childCount) {
                    queue.add(current.getChildAt(i))
                }
            }
        }
        return fallback
    }
}
