package com.nobbytasso.batterymanager

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import java.util.Date
import java.util.Locale

class DetailActivity : Activity() {

    private lateinit var pkg: String
    private var loadingNow = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        title = "詳細"

        pkg = intent.getStringExtra(EXTRA_PKG) ?: run {
            finish()
            return
        }
        val pkgUri = Uri.parse("package:$pkg")

        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            try {
                startActivity(Intent(ACTION_POWER_DETAIL, pkgUri))
            } catch (e: Exception) {
                openAppInfo(pkgUri)
            }
        }
        findViewById<Button>(R.id.btnAppInfo).setOnClickListener { openAppInfo(pkgUri) }

        val launch = packageManager.getLaunchIntentForPackage(pkg)
        val btnOpen = findViewById<Button>(R.id.btnOpen)
        if (launch == null) {
            btnOpen.visibility = View.GONE
        } else {
            btnOpen.setOnClickListener {
                try {
                    startActivity(launch)
                } catch (e: Exception) {
                    Toast.makeText(this, "起動できませんでした", Toast.LENGTH_SHORT).show()
                }
            }
        }

        findViewById<Button>(R.id.btnUninstall).setOnClickListener {
            // システムの確認ダイアログが出る。実際の削除はユーザーの承認後。
            try {
                startActivity(Intent(Intent.ACTION_DELETE, pkgUri))
            } catch (e: Exception) {
                Toast.makeText(this, "アンインストール画面を開けませんでした", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val info: PackageInfo = try {
            packageManager.getPackageInfo(pkg, 0)
        } catch (e: Exception) {
            // アンインストール済み
            Toast.makeText(this, "アンインストールされました", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        bind(info)

        // プロセスが再生成された直後など、一覧のデータが無い場合は読み直す
        if (BatteryRepo.snapshot == null && !loadingNow) {
            loadingNow = true
            val appCtx = applicationContext
            Thread {
                val snap = try {
                    BatteryRepo.load(appCtx)
                } catch (e: Exception) {
                    null
                }
                runOnUiThread {
                    loadingNow = false
                    if (snap == null || isDestroyed) return@runOnUiThread
                    BatteryRepo.snapshot = snap
                    try {
                        bind(packageManager.getPackageInfo(pkg, 0))
                    } catch (e: Exception) {
                        // 読み込み中にアンインストールされた
                    }
                }
            }.start()
        }
    }

    private fun bind(info: PackageInfo) {
        val pm = packageManager
        val entry = BatteryRepo.snapshot?.apps?.firstOrNull { it.pkg == pkg }
        val ai = info.applicationInfo

        findViewById<ImageView>(R.id.icon).setImageDrawable(
            try {
                pm.getApplicationIcon(pkg)
            } catch (e: Exception) {
                pm.defaultActivityIcon
            }
        )
        findViewById<TextView>(R.id.name).text =
            entry?.label ?: ai?.let { pm.getApplicationLabel(it).toString() } ?: pkg
        findViewById<TextView>(R.id.pkg).text = pkg

        val sb = StringBuilder()
        val snap = BatteryRepo.snapshot
        if (entry != null && snap != null) {
            sb.append("【バッテリー】\n")
            val mah = entry.mah
            if (mah != null) {
                val pct = if (snap.totalMah > 0) mah / snap.totalMah * 100 else 0.0
                sb.append(String.format(Locale.US, "推定消費量：%.2f mAh（アプリ合計の %.1f%%）\n", mah, pct))
                val onBattery = entry.onBatteryMah
                val onBatteryTotal = snap.totalOnBatteryMah
                if (onBattery != null && onBatteryTotal != null) {
                    val obPct = if (onBatteryTotal > 0) onBattery / onBatteryTotal * 100 else 0.0
                    sb.append(
                        String.format(
                            Locale.US, "うち電池駆動中：%.2f mAh（電池駆動中の合計の %.1f%%）\n", onBattery, obPct
                        )
                    )
                }
                sb.append("集計期間：前回のフル充電以降\n")
                if (entry.sharedCount > 1) {
                    sb.append("※ UID を ${entry.sharedCount} 個のアプリで共有しており、合算値です\n")
                }
                entry.breakdown?.let { sb.append("内訳（batterystats）：\n").append(it).append('\n') }
            } else {
                sb.append("推定消費量：未取得（一覧画面上部をタップして設定）\n")
            }
            sb.append("\n【使用状況（直近24時間）】\n")
            if (snap.hasUsage) {
                sb.append("画面上での使用時間：").append(formatDuration(entry.fgMs)).append('\n')
                sb.append("最終使用：")
                    .append(if (entry.lastUsed > 0) formatDate(entry.lastUsed) else "記録なし")
                    .append('\n')
            } else {
                sb.append("使用状況へのアクセスが未許可です\n")
            }
            sb.append('\n')
        }
        sb.append("【アプリ情報】\n")
        sb.append("バージョン：").append(info.versionName ?: "-").append('\n')
        sb.append("インストール：").append(formatDate(info.firstInstallTime)).append('\n')
        sb.append("最終更新：").append(formatDate(info.lastUpdateTime)).append('\n')
        sb.append("UID：").append(ai?.uid ?: "-").append('\n')
        val flags = ai?.flags ?: 0
        val isSystem = flags and ApplicationInfo.FLAG_SYSTEM != 0
        val isUpdatedSystem = flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
        val kind = when {
            ai == null -> "-"
            isUpdatedSystem -> "システムアプリ（アップデート済み）"
            isSystem -> "システムアプリ"
            else -> "ユーザーアプリ"
        }
        sb.append("種別：").append(kind)
        findViewById<TextView>(R.id.info).text = sb

        val btn = findViewById<Button>(R.id.btnUninstall)
        when {
            isUpdatedSystem -> {
                btn.isEnabled = true
                btn.text = "アップデートをアンインストール"
            }
            isSystem -> {
                btn.isEnabled = false
                btn.text = "アンインストール不可（システムアプリ）"
            }
            else -> {
                btn.isEnabled = true
                btn.text = "アンインストール"
            }
        }
    }

    private fun formatDate(ms: Long): String =
        DateFormat.format("yyyy/MM/dd HH:mm", Date(ms)).toString()

    private fun openAppInfo(pkgUri: Uri) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
        } catch (e: Exception) {
            Toast.makeText(this, "設定画面を開けませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    companion object {
        const val EXTRA_PKG = "pkg"
        private const val ACTION_POWER_DETAIL = "android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL"
    }
}
