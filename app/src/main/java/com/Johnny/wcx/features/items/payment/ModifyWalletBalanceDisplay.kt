package com.Johnny.wcx.features.items.payment

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.Johnny.wcx.dexkit.abc.IResolveDex
import com.Johnny.wcx.dexkit.dsl.dexMethod
import com.Johnny.wcx.features.core.ClickableFeature
import com.Johnny.wcx.features.core.Feature
import com.Johnny.wcx.preferences.WePrefs.Companion.prefOption
import com.Johnny.wcx.ui.content.AlertDialogContent
import com.Johnny.wcx.ui.content.Button
import com.Johnny.wcx.ui.content.DefaultColumn
import com.Johnny.wcx.ui.content.TextButton
import com.Johnny.wcx.ui.utils.showComposeDialog
import com.Johnny.wcx.utils.nul
import com.Johnny.wcx.utils.reflection.BString
import com.Johnny.wcx.utils.reflection.bool
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 伪装钱包余额文字。
 *
 * 零钱与零钱通**分开设置、分别生效**：钱包页两行同屏时零钱行只套零钱配置、
 * 零钱通行只套零钱通配置，互不串值。
 *
 * 目标判定（参考 WalletBalanceHook.kt 的 isLqtTarget，按控件实例而非方法名分流）：
 * e/g/f/setMoney 是零钱、零钱通两行共用入口，Ti(String) 一条链还会同时调
 * setFirstMoney + setNewMoney + g —— 按方法名分流必然把两行刷成同一个值。
 * 这里对每个 setter 统一按「这个金额控件属于哪一行」判定：
 *   1) 控件附近视图树文字（最近一层命中即止）：「零钱通/理财通/账户余额」→ 零钱通；
 *      「我的零钱/钱包余额/零钱」→ 零钱；同一层同时出现两类标签视为不可判，上交；
 *   2) 全窗口按纵向距离找最近行标签（钱包页列表兜底）；
 *   3) Activity 类名 / Fragment reportUrl（详情页兜底，参考 WalletBalanceHook.kt）；
 *   4) 方法名经验提示（setNewMoney → 零钱通，setFirstMoney → 零钱）；
 *   5) 默认零钱。
 */
@Feature(name = "修改显示余额", categories = ["红包与支付"], description = "伪装钱包余额文字\n零钱与零钱通分开设置：各自支持固定文本或实时增减（发红包后自动变化），两行同屏各显各的、互不串值")
object ModifyWalletBalanceDisplay : ClickableFeature(), IResolveDex {

    /** 零钱 */
    private const val KEY_BALANCE = "fake_wallet_balance"
    private const val KEY_REALTIME = "fake_wallet_balance_realtime"
    private const val KEY_REALTIME_OFFSET = "fake_wallet_balance_realtime_offset"

    /** 零钱通 */
    private const val KEY_LQT_BALANCE = "fake_wallet_lqt_balance"
    private const val KEY_LQT_REALTIME = "fake_wallet_lqt_realtime"
    private const val KEY_LQT_REALTIME_OFFSET = "fake_wallet_lqt_realtime_offset"

    /** 零钱余额显示 setter（微信 8.0.69-8.0.77 实测：WcPayMoneyLoadingView.setFirstMoney）。 */
    private val methodSetFirstMoney by dexMethod {
        matcher {
            declaredClass = "com.tencent.mm.plugin.wallet_core.ui.view.WcPayMoneyLoadingView"
            name = "setFirstMoney"
            paramTypes(BString)
        }
    }

    /** 零钱通余额显示 setter（微信 8.0.69-8.0.77 实测：WcPayMoneyLoadingView.setNewMoney）。 */
    private val methodSetNewMoney by dexMethod {
        matcher {
            declaredClass = "com.tencent.mm.plugin.wallet_core.ui.view.WcPayMoneyLoadingView"
            name = "setNewMoney"
            paramTypes(BString)
        }
    }

    /**
     * 8.0.77 实测：网络结算场景返回后（onGYNetEnd/doScene 回调）会用真实余额再次调用
     * WcPayMoneyLoadingView.e(String, boolean) 刷新显示，导致伪装金额"显示一秒后恢复"。
     * e 是零钱 / 零钱通共用入口，按控件归属分流；匹配不到时静默跳过（allowFailure）。
     */
    private val methodE by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = "com.tencent.mm.plugin.wallet_core.ui.view.WcPayMoneyLoadingView"
            name = "e"
            paramTypes(BString, bool)
        }
    }

    /**
     * 8.0.77 实测：动画统一入口 WcPayMoneyLoadingView.Ti(String) 一次调用同时设置
     * setFirstMoney + setNewMoney + g(String, boolean)。g 与 e 一样两行共用，
     * 按控件归属分流（此前固定套零钱配置，是零钱通被刷成零钱值的来源）。
     */
    private val methodG by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = "com.tencent.mm.plugin.wallet_core.ui.view.WcPayMoneyLoadingView"
            name = "g"
            paramTypes(BString, bool)
        }
    }

    /** 8.0.77 实测：钱包页/服务页列表入口之一 f(String, boolean, boolean, boolean)。 */
    private val methodF by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = "com.tencent.mm.plugin.wallet_core.ui.view.WcPayMoneyLoadingView"
            name = "f"
            paramTypes(BString, bool, bool, bool)
        }
    }

    /** 兜底：WcPayMoneyLoadingView.setMoney(String)（8.0.77 亦有调用者），两行共用入口。 */
    private val methodSetMoney by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = "com.tencent.mm.plugin.wallet_core.ui.view.WcPayMoneyLoadingView"
            name = "setMoney"
            paramTypes(BString)
        }
    }

    /** Kinda 框架钱包页入口（WalletBalanceHook.kt 主导入点）：setMoney(long 分, boolean)。 */
    private val methodKindaSetMoney by dexMethod(allowFailure = true) {
        matcher {
            declaredClass = "com.tencent.kinda.framework.widget.base.KindaMoneyLoadingView"
            name = "setMoney"
            paramTypes(java.lang.Long.TYPE, bool)
        }
    }

    /** 零钱固定伪装文本（实时模式关闭时生效）。 */
    private var balance by prefOption(KEY_BALANCE, nul<String>())

    /** 零钱实时增减开关：显示 = 真实零钱余额 ± 金额。 */
    private var realtimeEnabled by prefOption(KEY_REALTIME, false)

    /** 零钱实时增减金额（元），正加负减，支持小数；留空视为 0。 */
    private var realtimeOffsetYuan by prefOption(KEY_REALTIME_OFFSET, "")

    /** 零钱通固定伪装文本（实时模式关闭时生效）。 */
    private var lqtBalance by prefOption(KEY_LQT_BALANCE, nul<String>())

    /** 零钱通实时增减开关：显示 = 真实零钱通余额 ± 金额。 */
    private var lqtRealtimeEnabled by prefOption(KEY_LQT_REALTIME, false)

    /** 零钱通实时增减金额（元），正加负减，支持小数；留空视为 0。 */
    private var lqtRealtimeOffsetYuan by prefOption(KEY_LQT_REALTIME_OFFSET, "")

    override fun onEnable() {
        // 字符串入口统一走 rewriteString：每个 setter 都按控件归属取对应配置，
        // 零钱行只吃零钱配置、零钱通行只吃零钱通配置。
        methodSetFirstMoney.hookBefore {
            val raw = args[0] as? String ?: return@hookBefore
            args[0] = rewriteString(thisObject, HINT_BALANCE, raw)
        }
        methodSetNewMoney.hookBefore {
            val raw = args[0] as? String ?: return@hookBefore
            args[0] = rewriteString(thisObject, HINT_LQT, raw)
        }
        if (!methodE.isPlaceholder) {
            methodE.hookBefore {
                val raw = args[0] as? String ?: return@hookBefore
                args[0] = rewriteString(thisObject, null, raw)
            }
        }
        if (!methodG.isPlaceholder) {
            methodG.hookBefore {
                val raw = args[0] as? String ?: return@hookBefore
                args[0] = rewriteString(thisObject, null, raw)
            }
        }
        if (!methodF.isPlaceholder) {
            methodF.hookBefore {
                val raw = args[0] as? String ?: return@hookBefore
                args[0] = rewriteString(thisObject, null, raw)
            }
        }
        if (!methodSetMoney.isPlaceholder) {
            methodSetMoney.hookBefore {
                val raw = args[0] as? String ?: return@hookBefore
                args[0] = rewriteString(thisObject, null, raw)
            }
        }
        // Kinda 钱包页：金额单位是「分」，按控件归属换算后回填。
        if (!methodKindaSetMoney.isPlaceholder) {
            methodKindaSetMoney.hookBefore {
                val rawCents = args[0] as? Long ?: return@hookBefore
                val lqt = isLqtTarget(thisObject, null)
                args[0] = applyConfigCents(
                    rawCents,
                    if (lqt) lqtBalance else balance,
                    if (lqt) lqtRealtimeEnabled else realtimeEnabled,
                    if (lqt) lqtRealtimeOffsetYuan else realtimeOffsetYuan
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // 目标判定：这个金额控件属于零钱还是零钱通（参考 WalletBalanceHook.kt）
    // ------------------------------------------------------------------

    /** 方法名经验提示：setNewMoney → 零钱通，setFirstMoney → 零钱。 */
    private const val HINT_LQT = true
    private const val HINT_BALANCE = false

    private fun isLqtTarget(thisObj: Any?, methodHint: Boolean?): Boolean {
        val view = resolveView(thisObj)
        val act = view?.let { activityOf(it) }
        // (1) Activity 类名（参考 WalletBalanceHook.kt 首位判据）：
        //     Lqt/MoneyFund 详情页直接判定，不再被页面零散「钱包」字样干扰。
        if (act != null) {
            val actName = act.javaClass.name
            if (actName.contains("Lqt", ignoreCase = true) ||
                actName.contains("MoneyFund", ignoreCase = true)
            ) {
                return true
            }
        }
        if (view != null) {
            // (2) 控件附近视图树（最近一层命中即止，钱包页两行同屏也能各归各）
            viewTreeTarget(view)?.let { return it }
            // (3) 全窗口最近行标签（列表兜底）
            nearestLabelTarget(view)?.let { return it }
            // (4) Fragment reportUrl（详情页兜底）
            if (act != null) {
                val reportUrl = fragmentReportUrl(act)
                if (reportUrl != null) {
                    if (reportUrl.contains("LQTDetail", ignoreCase = true) ||
                        reportUrl.contains("Lqt", ignoreCase = true)
                    ) {
                        return true
                    }
                    if (reportUrl.contains("BalanceEntry", ignoreCase = true)) {
                        return false
                    }
                }
            }
        }
        // (5) 方法名提示；(6) 默认零钱
        return methodHint ?: false
    }

    private enum class Marker { LQT, BALANCE, BOTH, NONE }

    /** 单段文字归类：「零钱通」优先于「零钱」（"零钱"是"零钱通"子串）。
     *  「钱包」（服务页钱包入口 / 钱包余额）归零钱侧——否则服务页金额会被
     *  附近「理财通」图标误判成零钱通配置。 */
    private fun classifyMarker(text: String?): Marker {
        val t = text.orEmpty().replace("\\s+".toRegex(), "")
        if (t.isEmpty()) return Marker.NONE
        val lqt = t.contains("零钱通") || t.contains("理财通") || t.contains("账户余额")
        val bal = t.replace("零钱通", "").replace("理财通", "").contains("零钱") ||
            t.contains("钱包")
        return when {
            lqt && bal -> Marker.BOTH
            lqt -> Marker.LQT
            bal -> Marker.BALANCE
            else -> Marker.NONE
        }
    }

    /**
     * 从控件向上逐层扫所在子树的文字（最近一层命中即止）。
     * 同一层同时出现两类标签（扫到了整段/整页）视为不可判，继续向上只会更不可判，
     * 直接交由 [nearestLabelTarget] 按距离裁定。
     */
    private fun viewTreeTarget(view: View): Boolean? {
        var v: View? = view
        var depth = 0
        while (v != null && depth < 6) {
            when (subtreeMarker(v, 4)) {
                Marker.LQT -> return true
                Marker.BALANCE -> return false
                else -> {}
            }
            v = v.parent as? View
            depth++
        }
        return null
    }

    private fun subtreeMarker(view: View, maxDepth: Int): Marker {
        var lqt = false
        var bal = false
        fun visit(v: View, depth: Int) {
            val m = classifyMarker(v.contentDescription?.toString())
            if (m == Marker.LQT) lqt = true
            if (m == Marker.BALANCE) bal = true
            if (v is TextView) {
                val mt = classifyMarker(v.text?.toString())
                if (mt == Marker.LQT) lqt = true
                if (mt == Marker.BALANCE) bal = true
            }
            if (v is ViewGroup && depth > 0) {
                for (i in 0 until v.childCount) {
                    visit(v.getChildAt(i), depth - 1)
                }
            }
        }
        visit(view, maxDepth)
        return when {
            lqt && bal -> Marker.BOTH
            lqt -> Marker.LQT
            bal -> Marker.BALANCE
            else -> Marker.NONE
        }
    }

    /** 全窗口按纵向距离找与金额控件同排的最近行标签（钱包页列表兜底）。 */
    private fun nearestLabelTarget(view: View): Boolean? {
        val root = view.rootView as? ViewGroup ?: return null
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val cx = loc[0] + view.width / 2f
        val cy = loc[1] + view.height / 2f
        var best: Boolean? = null
        var bestDist = Float.MAX_VALUE
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 4000) {
            val v = queue.removeFirst()
            visited++
            if (v !== view && v is TextView) {
                val m = classifyMarker(v.text?.toString())
                if (m == Marker.LQT || m == Marker.BALANCE) {
                    v.getLocationOnScreen(loc)
                    val dist = Math.abs(loc[1] + v.height / 2f - cy) * 4f +
                        Math.abs(loc[0] + v.width / 2f - cx)
                    if (dist < bestDist) {
                        bestDist = dist
                        best = m == Marker.LQT
                    }
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    queue.add(v.getChildAt(i))
                }
            }
        }
        return best
    }

    /** 从 thisObj 解析真实 Android View（处理 Kinda 框架包装类，参考 WalletBalanceHook.kt）。 */
    private fun resolveView(thisObj: Any?): View? {
        return when (thisObj) {
            null -> null
            is View -> thisObj
            else -> {
                runCatching {
                    val m = thisObj.javaClass.getMethod("getView")
                    m.isAccessible = true
                    m.invoke(thisObj) as? View
                }.getOrNull() ?: runCatching {
                    val f = thisObj.javaClass.getDeclaredField("loadingView")
                    f.isAccessible = true
                    f.get(thisObj) as? View
                }.getOrNull()
            }
        }
    }

    private fun activityOf(view: View): Activity? {
        var current: Context? = view.context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    /** Fragment reportUrl（详情页判据，参考 WalletBalanceHook.kt；反射失败静默跳过）。 */
    private fun fragmentReportUrl(act: Activity): String? {
        val fragment = runCatching {
            val m = act.javaClass.getMethod("topShowFragment")
            m.isAccessible = true
            m.invoke(act)
        }.getOrNull() ?: runCatching {
            val m = act.javaClass.getMethod("getFragmentList")
            m.isAccessible = true
            (m.invoke(act) as? List<*>)?.lastOrNull()
        }.getOrNull() ?: return null
        return runCatching {
            val rm = fragment.javaClass.getMethod("getReportUrl")
            rm.isAccessible = true
            rm.invoke(fragment) as? String
        }.getOrNull()
    }

    // ------------------------------------------------------------------
    // 金额改写
    // ------------------------------------------------------------------

    /** 按控件归属选配置后改写字符串金额（methodHint 仅在视图判据全部失效时生效）。 */
    private fun rewriteString(thisObj: Any?, methodHint: Boolean?, raw: String): String {
        val lqt = isLqtTarget(thisObj, methodHint)
        return if (lqt) {
            applyConfig(raw, lqtBalance, lqtRealtimeEnabled, lqtRealtimeOffsetYuan)
        } else {
            applyConfig(raw, balance, realtimeEnabled, realtimeOffsetYuan)
        }
    }

    /**
     * 实时模式：在微信真实余额数字上增减并保留原格式；否则用固定文本。
     *
     * 幂等防护（raw→输出 映射）：服务页等路径的余额文本会经过多个 hook 点，两条独立路径
     * 收到同一份原始文本会各自变换（叠加成双倍）——对同一原始文本**重放返回同一输出**；
     * 收到的文本是某次变换的输出（链式下发）时直接放行。碰撞（真实余额恰好等于输出）无害。
     */
    private fun applyConfig(raw: String, fixed: String?, realtime: Boolean, offsetText: String): String {
        if (realtime) {
            val offset = offsetText.trim().toDoubleOrNull() ?: return raw
            // key 含配置组合: 改 offset/开关后旧输出自动失效(修复"改配置要重启微信才生效")
            val key = "$offset|$raw"
            synchronized(rawToOutput) {
                rawToOutput[key]?.let { return it }
                if (rawToOutput.containsValue(raw)) return raw
            }
            val out = applyRealtimeOffset(raw, offset) ?: return raw
            synchronized(rawToOutput) {
                rawToOutput[key] = out
                while (rawToOutput.size > 64) {
                    val it = rawToOutput.entries.iterator()
                    if (it.hasNext()) { it.next(); it.remove() } else break
                }
            }
            return out
        }
        return fixed ?: raw
    }

    /** Kinda 入口：金额单位「分」。实时 = 真实 ± 增减（负数钳 0）；否则固定金额。 */
    private fun applyConfigCents(rawCents: Long, fixed: String?, realtime: Boolean, offsetText: String): Long {
        if (realtime) {
            val offsetCents = parseToCents(offsetText) ?: return rawCents
            return (rawCents + offsetCents).coerceAtLeast(0L)
        }
        val fixedCents = parseToCents(fixed ?: return rawCents) ?: return rawCents
        return fixedCents
    }

    /** 配置值 → 分（微信金额底层单位）。支持 "123.45" / "¥123.45" / "1,234.56"。 */
    private fun parseToCents(text: String): Long? {
        val cleaned = text.replace("¥", "").replace("￥", "")
            .replace(",", "").replace("元", "").trim()
        if (cleaned.isEmpty()) return null
        return runCatching {
            BigDecimal(cleaned)
                .multiply(BigDecimal("100"))
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact()
        }.getOrNull()
    }

    /** raw→输出 LRU（access-order，64 条上限），见 [applyConfig]。 */
    private val rawToOutput = LinkedHashMap<String, String>(64, 0.75f, true)

    /** 金额数字：兼容千分位逗号（"1,234.56"）与普通数字（"1234.56"）。 */
    private val AMOUNT_RE = Regex("(\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)")

    /**
     * 在真实余额文本的数字部分上增减 offset（元），保留前缀/后缀格式。
     * - 千分位：原串带逗号时按原格式回填（修复旧版只匹配到逗号前数字导致 "0,234.56"/"---" 的问题）；
     * - 结果为负：微信金额组件不支持负数（显示 ---），钳制为 0.00。
     */
    private fun applyRealtimeOffset(raw: String, offsetYuan: Double): String? {
        val m = AMOUNT_RE.find(raw) ?: return null
        val grouped = m.groupValues[1].contains(',')
        val realYuan = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
        val prefix = raw.substring(0, m.range.first)
        val suffix = raw.substring(m.range.last + 1)
        val result = BigDecimal.valueOf(realYuan).add(BigDecimal.valueOf(offsetYuan))
        if (result.signum() < 0) return prefix + "0.00" + suffix
        val shown = result
            .setScale(2, RoundingMode.HALF_UP)
            .stripTrailingZeros()
            .toPlainString()
        return prefix + (if (grouped) withThousandsSeparator(shown) else shown) + suffix
    }

    /** "1234567.89" → "1,234,567.89"（仅整数部分加千分位，小数部分原样）。 */
    private fun withThousandsSeparator(amount: String): String {
        val dot = amount.indexOf('.')
        val intPart = if (dot >= 0) amount.substring(0, dot) else amount
        val fracPart = if (dot >= 0) amount.substring(dot) else ""
        val sb = StringBuilder(intPart.length + intPart.length / 3)
        for (i in intPart.indices) {
            sb.append(intPart[i])
            val remaining = intPart.length - 1 - i
            if (remaining > 0 && remaining % 3 == 0) sb.append(',')
        }
        return sb.toString() + fracPart
    }

    override fun onClick(context: ComponentActivity) {
        showComposeDialog(context) {
            var balanceInput by remember { mutableStateOf(balance ?: "") }
            var rtState by remember { mutableStateOf(realtimeEnabled) }
            var rtOffsetInput by remember { mutableStateOf(realtimeOffsetYuan) }
            var lqtBalanceInput by remember { mutableStateOf(lqtBalance ?: "") }
            var lqtRtState by remember { mutableStateOf(lqtRealtimeEnabled) }
            var lqtRtOffsetInput by remember { mutableStateOf(lqtRealtimeOffsetYuan) }

            AlertDialogContent(
                title = { Text("修改显示余额") },
                text = {
                    DefaultColumn(scrollable = true) {
                        // ===== 零钱 =====
                        Text(
                            "零钱",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        ListItem(
                            modifier = Modifier.clickable { rtState = !rtState },
                            trailingContent = { Switch(checked = rtState, onCheckedChange = null) },
                            headlineContent = { Text("实时增减") },
                            supportingContent = { Text("显示 = 真实零钱 ± 金额，发红包后自动变化") }
                        )
                        if (rtState) {
                            OutlinedTextField(
                                value = rtOffsetInput,
                                onValueChange = { rtOffsetInput = it },
                                label = { Text("增减金额(元)，正加负减，可小数，如 10 或 -5.5") }
                            )
                        } else {
                            TextField(
                                value = balanceInput,
                                onValueChange = { balanceInput = it },
                                label = { Text("零钱固定余额 (留空不修改)") })
                        }
                        // ===== 零钱通 =====
                        Text(
                            "零钱通",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(top = 12.dp)
                        )
                        ListItem(
                            modifier = Modifier.clickable { lqtRtState = !lqtRtState },
                            trailingContent = { Switch(checked = lqtRtState, onCheckedChange = null) },
                            headlineContent = { Text("实时增减") },
                            supportingContent = { Text("显示 = 真实零钱通 ± 金额，发红包后自动变化") }
                        )
                        if (lqtRtState) {
                            OutlinedTextField(
                                value = lqtRtOffsetInput,
                                onValueChange = { lqtRtOffsetInput = it },
                                label = { Text("增减金额(元)，正加负减，可小数，如 10 或 -5.5") }
                            )
                        } else {
                            TextField(
                                value = lqtBalanceInput,
                                onValueChange = { lqtBalanceInput = it },
                                label = { Text("零钱通固定余额 (留空不修改)") })
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        realtimeEnabled = rtState
                        realtimeOffsetYuan = rtOffsetInput
                        if (!rtState) {
                            balance = if (!balanceInput.isBlank()) balanceInput else null
                        }
                        lqtRealtimeEnabled = lqtRtState
                        lqtRealtimeOffsetYuan = lqtRtOffsetInput
                        if (!lqtRtState) {
                            lqtBalance = if (!lqtBalanceInput.isBlank()) lqtBalanceInput else null
                        }
                        onDismiss()
                    }) { Text("确定") }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } }
            )
        }
    }
}
