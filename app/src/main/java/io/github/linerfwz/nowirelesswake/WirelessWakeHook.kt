package io.github.linerfwz.nowirelesswake

import android.content.Context
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.reflect.Method

class WirelessWakeHook : IXposedHookLoadPackage {

    companion object {
        private const val TARGET_PKG = "com.sonymobile.wirelesschargemanager"
    }

    @Volatile
    private var cachedTargetUid: Int = -1

    private fun isFromWirelessChargeManager(pms: Any, args: Array<Any?>?): Boolean {
        if (args == null) return false

        // 1. 直接匹配调用方 opPackageName
        if (args.any { it == TARGET_PKG }) return true

        // 2. 兜底匹配动态获取的 UID（避免硬编码 10310，兼容系统更新后 UID 变化）
        var uid = cachedTargetUid
        if (uid < 10000) {
            uid = runCatching {
                val context = XposedHelpers.getObjectField(pms, "mContext") as Context
                context.packageManager.getApplicationInfo(TARGET_PKG, 0).uid
            }.getOrDefault(-1)
            if (uid >= 10000) {
                cachedTargetUid = uid
            }
        }
        return uid >= 10000 && args.any { it is Int && it == uid }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "android") return

        // 1. 屏蔽原生无线充检测器（同时阻止无线充重复提示音/震动）
        runCatching {
            val detectorClass = XposedHelpers.findClassIfExists(
                "com.android.server.power.WirelessChargerDetector",
                lpparam.classLoader
            )
            if (detectorClass != null) {
                XposedBridge.hookAllMethods(
                    detectorClass,
                    "update",
                    XC_MethodReplacement.returnConstant(false)
                )
            }
        }

        val pmsClass = XposedHelpers.findClassIfExists(
            "com.android.server.power.PowerManagerService",
            lpparam.classLoader
        ) ?: return

        // 2. 屏蔽系统自身的无线充（plugType == 4）唤醒判断，不影响有线充电
        runCatching {
            XposedBridge.hookAllMethods(
                pmsClass,
                "shouldWakeUpWhenPluggedOrUnpluggedLocked",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val oldPlugType = param.args?.getOrNull(1) as? Int ?: 0
                        val dockedWireless = param.args?.getOrNull(2) as? Boolean ?: false
                        val currentPlugType = runCatching {
                            XposedHelpers.getIntField(param.thisObject, "mPlugType")
                        }.getOrDefault(0)

                        if (dockedWireless || oldPlugType == 4 || currentPlugType == 4) {
                            param.result = false
                        }
                    }
                }
            )
        }

        // 3. 精准拦截 com.sonymobile.wirelesschargemanager 发起的所有 wakeUp / WakeLock 亮屏
        val blockWakeHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (isFromWirelessChargeManager(param.thisObject, param.args)) {
                    XposedBridge.log("NoWirelessWake: blocked wake from $TARGET_PKG via ${param.method.name}")
                    val retType = (param.method as? Method)?.returnType
                    param.result = if (retType == java.lang.Boolean.TYPE) false else null
                }
            }
        }

        listOf("wakeUpInternal", "wakeUpNoUpdateLocked", "wakePowerGroupLocked").forEach { methodName ->
            runCatching {
                val hooked = XposedBridge.hookAllMethods(pmsClass, methodName, blockWakeHook)
                XposedBridge.log("NoWirelessWake: hooked $methodName (${hooked.size})")
            }
        }
    }
}
