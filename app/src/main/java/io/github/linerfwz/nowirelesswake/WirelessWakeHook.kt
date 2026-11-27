package io.github.linerfwz.nowirelesswake

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class WirelessWakeHook : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != "android") return

        // 1. 屏蔽无线充检测器判定，同时阻止无线充唤醒与重复提示音/震动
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

        // 2. 双保险：拦截 PowerManagerService 中针对无线充电 (plugType == 4) 的唤醒判断
        val pmsClass = XposedHelpers.findClassIfExists(
            "com.android.server.power.PowerManagerService",
            lpparam.classLoader
        )
        if (pmsClass != null) {
            XposedBridge.hookAllMethods(
                pmsClass,
                "shouldWakeUpWhenPluggedOrUnpluggedLocked",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val oldPlugType = param.args.getOrNull(1) as? Int ?: 0
                        val dockedWireless = param.args.getOrNull(2) as? Boolean ?: false
                        val currentPlugType = runCatching {
                            XposedHelpers.getIntField(param.thisObject, "mPlugType")
                        }.getOrDefault(0)

                        // BatteryManager.BATTERY_PLUGGED_WIRELESS == 4
                        if (dockedWireless || oldPlugType == 4 || currentPlugType == 4) {
                            param.result = false
                        }
                    }
                }
            )
        }
    }
}
