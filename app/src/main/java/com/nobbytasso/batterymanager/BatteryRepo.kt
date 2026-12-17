package com.nobbytasso.batterymanager

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process

data class AppEntry(
    val pkg: String,
    val label: String,
    val uid: Int,
    val isSystem: Boolean,
    val isUpdatedSystem: Boolean,
    /** 前回のフル充電以降の推定消費量。権限がない・記録がない場合は null */
    val mah: Double?,
    /** mah のうち電池駆動中（電源未接続時）の分。OS が電源状態別の内訳を出さない場合は null */
    val onBatteryMah: Double?,
    /** batterystats の内訳（生テキスト） */
    val breakdown: String?,
    /** 同じ UID を共有するパッケージ数（mAh は UID 単位の値） */
    val sharedCount: Int,
    /** 直近24時間のフォアグラウンド時間 */
    val fgMs: Long,
    val lastUsed: Long,
)

data class Snapshot(
    val apps: List<AppEntry>,
    val hasUsage: Boolean,
    val hasBattery: Boolean,
    val batteryError: String?,
    val totalMah: Double,
    /** 電池駆動中の合計。OS が電源状態別の内訳を出さない場合は null */
    val totalOnBatteryMah: Double?,
)

class UidPower(val mah: Double, val detail: String, val onBatteryMah: Double?)

object BatteryRepo {
    const val USAGE_WINDOW_MS = 24L * 60 * 60 * 1000

    @Volatile
    var snapshot: Snapshot? = null

    fun hasUsageAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = ops.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName
        )
        return when (mode) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT ->
                ctx.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
                    PackageManager.PERMISSION_GRANTED
            else -> false
        }
    }

    fun hasBatteryPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.BATTERY_STATS) == PackageManager.PERMISSION_GRANTED

    /** 重い処理。必ずバックグラウンドスレッドから呼ぶ。 */
    fun load(ctx: Context): Snapshot {
        val pm = ctx.packageManager
        val now = System.currentTimeMillis()

        val usageOk = hasUsageAccess(ctx)
        val usage: Map<String, UsageStats> = if (usageOk) {
            try {
                val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                usm.queryAndAggregateUsageStats(now - USAGE_WINDOW_MS, now)
            } catch (e: Exception) {
                emptyMap()
            }
        } else {
            emptyMap()
        }

        val batteryOk = hasBatteryPermission(ctx)
        var power: Map<Int, UidPower> = emptyMap()
        var error: String? = null
        if (batteryOk) {
            try {
                power = readDumpsys()
                if (power.isEmpty()) {
                    error = "batterystats からアプリ別の消費量を読み取れませんでした" +
                        "（使用状況へのアクセスも必要です）"
                }
            } catch (e: Exception) {
                error = "dumpsys の実行に失敗: ${e.message}"
            }
        }

        val hasOnBattery = power.values.any { it.onBatteryMah != null }
        val infos = pm.getInstalledApplications(0)
        val uidCount = infos.groupingBy { it.uid }.eachCount()
        val apps = infos.map { ai ->
            val p = power[ai.uid]
            val u = usage[ai.packageName]
            AppEntry(
                pkg = ai.packageName,
                label = pm.getApplicationLabel(ai).toString(),
                uid = ai.uid,
                isSystem = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                isUpdatedSystem = ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0,
                mah = if (power.isNotEmpty()) (p?.mah ?: 0.0) else null,
                onBatteryMah = if (hasOnBattery) (p?.onBatteryMah ?: 0.0) else null,
                breakdown = p?.detail?.takeIf { it.isNotEmpty() },
                sharedCount = uidCount[ai.uid] ?: 1,
                fgMs = u?.totalTimeInForeground ?: 0L,
                lastUsed = u?.lastTimeUsed ?: 0L,
            )
        }
        return Snapshot(
            apps = apps,
            hasUsage = usageOk,
            hasBattery = power.isNotEmpty(),
            batteryError = error,
            totalMah = power.values.sumOf { it.mah },
            totalOnBatteryMah = if (hasOnBattery) {
                power.values.sumOf { it.onBatteryMah ?: 0.0 }
            } else {
                null
            },
        )
    }

    private fun readDumpsys(): Map<Int, UidPower> {
        val proc = ProcessBuilder("dumpsys", "batterystats")
            .redirectErrorStream(true)
            .start()
        try {
            return proc.inputStream.bufferedReader().useLines { parsePowerUse(it) }
        } finally {
            proc.destroy()
        }
    }

    private val UID_LINE = Regex("^\\s*[Uu][Ii][Dd] (\\S+): ([0-9.]+)(.*)$")
    private val POWER_STATE_LINE = Regex("^\\s*\\(((?:not )?on battery)\\b[^)]*\\)(.*)$")
    // "cpu=1.84" は部品ごとの合計、"cpu:fg=0.5" はその内数なので後者には一致させない
    private val COMPONENT = Regex("(?:^|\\s)[^\\s=:()]+=([0-9.]+)")
    private val APP_UID = Regex("^u(\\d+)a(\\d+)$")

    private fun indentOf(s: String): Int {
        var i = 0
        while (i < s.length && s[i] == ' ') i++
        return i
    }

    private fun parseUid(s: String): Int? {
        s.toIntOrNull()?.let { return it }
        val m = APP_UID.find(s) ?: return null
        val user = m.groupValues[1].toIntOrNull() ?: return null
        val app = m.groupValues[2].toIntOrNull() ?: return null
        return user * 100000 + 10000 + app
    }

    /**
     * `dumpsys batterystats` の "Estimated power use (mAh)" セクションを読む。
     * UID 行が1行完結の形式（Android 12〜14）と、内訳が後続のインデント行に
     * 続く形式（それ以降）の両方を受け付ける。UID 行のインデントは見出しより
     * 深い場合と、見出しと同じ場合（Android 17）がある。
     *
     * 内訳に "(on battery, screen on) cpu=…" のような電源状態別の行があれば、
     * 電池駆動中の行の部品別の値を合計して [UidPower.onBatteryMah] とする。
     */
    fun parsePowerUse(lines: Sequence<String>): Map<Int, UidPower> {
        val result = HashMap<Int, UidPower>()
        var inSection = false
        var headerIndent = 0
        var curUid = -1
        var curMah = 0.0
        var curIndent = 0
        var curOnBattery: Double? = null
        val sb = StringBuilder()

        fun flush() {
            if (curUid >= 0) {
                // 出力は有効数字3桁に丸められているため、合計値をわずかに超えることがある
                val onBattery = curOnBattery?.coerceAtMost(curMah)
                result[curUid] = UidPower(curMah, sb.toString().trim(), onBattery)
            }
            curUid = -1
            curOnBattery = null
            sb.setLength(0)
        }

        for (line in lines) {
            if (!inSection) {
                if (line.contains("Estimated power use")) {
                    inSection = true
                    headerIndent = indentOf(line)
                }
                continue
            }
            if (line.isBlank()) break
            val m = UID_LINE.find(line)
            // Android 17 では UID 行が見出しと同じインデントで出力される
            val indent = indentOf(line)
            if (indent < headerIndent || (indent == headerIndent && m == null)) break

            if (m != null) {
                flush()
                val uid = parseUid(m.groupValues[1])
                if (uid != null) {
                    curUid = uid
                    curMah = m.groupValues[2].toDoubleOrNull() ?: 0.0
                    curIndent = indent
                    sb.append(m.groupValues[3].trim())
                }
                continue
            }
            if (curUid >= 0 && indent > curIndent) {
                sb.append('\n').append(line.trim())
                POWER_STATE_LINE.find(line)?.let { state ->
                    val mah = if (state.groupValues[1] == "on battery") {
                        COMPONENT.findAll(state.groupValues[2])
                            .sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
                    } else {
                        0.0
                    }
                    curOnBattery = (curOnBattery ?: 0.0) + mah
                }
            } else {
                flush()
            }
        }
        flush()
        return result
    }
}

fun formatDuration(ms: Long): String {
    val totalMin = ms / 60000
    val h = totalMin / 60
    val m = totalMin % 60
    return when {
        h > 0 -> "${h}時間${m}分"
        m > 0 -> "${m}分"
        ms > 0 -> "1分未満"
        else -> "0分"
    }
}
