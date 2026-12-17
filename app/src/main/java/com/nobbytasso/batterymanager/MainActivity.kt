package com.nobbytasso.batterymanager

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.SearchView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var loading: ProgressBar
    private val adapter = AppAdapter()

    private var sort = SORT_BATTERY
    private var showSystem = false
    private var onBatteryOnly = false
    private var query = ""
    private var loadingNow = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        loading = findViewById(R.id.loading)

        val prefs = getPreferences(Context.MODE_PRIVATE)
        sort = prefs.getInt(PREF_SORT, SORT_BATTERY).coerceIn(SORT_BATTERY, SORT_NAME)
        showSystem = prefs.getBoolean(PREF_SYSTEM, false)
        onBatteryOnly = prefs.getBoolean(PREF_ON_BATTERY, false)
        query = savedInstanceState?.getString(STATE_QUERY) ?: ""

        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ ->
            startActivity(
                Intent(this, DetailActivity::class.java)
                    .putExtra(DetailActivity.EXTRA_PKG, adapter.getItem(pos).pkg)
            )
        }
        status.setOnClickListener { showSetup() }
        status.text = "読み込み中…"

        // 画面回転などで再生成された場合は、前回の結果をすぐ表示する
        if (BatteryRepo.snapshot != null) render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_QUERY, query)
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun savePrefs() {
        getPreferences(Context.MODE_PRIVATE).edit()
            .putInt(PREF_SORT, sort)
            .putBoolean(PREF_SYSTEM, showSystem)
            .putBoolean(PREF_ON_BATTERY, onBatteryOnly)
            .apply()
    }

    private fun reload() {
        if (loadingNow) return
        loadingNow = true
        loading.visibility = View.VISIBLE
        val appCtx = applicationContext
        Thread {
            val snap = try {
                BatteryRepo.load(appCtx)
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                loadingNow = false
                if (isDestroyed) return@runOnUiThread
                loading.visibility = View.INVISIBLE
                if (snap != null) {
                    BatteryRepo.snapshot = snap
                    render()
                } else {
                    status.text = "読み込みに失敗しました。メニューの「更新」で再試行してください。"
                }
            }
        }.start()
    }

    private fun render() {
        val snap = BatteryRepo.snapshot ?: return
        var items = snap.apps
        if (!showSystem) items = items.filter { !it.isSystem || it.isUpdatedSystem }
        val q = query.trim()
        if (q.isNotEmpty()) {
            items = items.filter {
                it.label.contains(q, ignoreCase = true) || it.pkg.contains(q, ignoreCase = true)
            }
        }

        // 電源状態別の内訳が無い OS では、設定に関わらず全体の値を使う
        val onBatteryTotal = if (onBatteryOnly) snap.totalOnBatteryMah else null
        val total = onBatteryTotal ?: snap.totalMah
        val mahOf: (AppEntry) -> Double =
            if (onBatteryTotal != null) { e -> e.onBatteryMah ?: 0.0 } else { e -> e.mah ?: 0.0 }

        val byBattery = compareByDescending(mahOf).thenByDescending { it.fgMs }
        val byTime = compareByDescending<AppEntry> { it.fgMs }.thenByDescending(mahOf)
        items = when (sort) {
            SORT_NAME -> items.sortedBy { it.label.lowercase(Locale.getDefault()) }
            SORT_TIME -> items.sortedWith(byTime)
            else -> items.sortedWith(if (snap.hasBattery) byBattery else byTime)
        }
        adapter.set(items, snap.hasBattery, total, mahOf)

        if (items.isEmpty()) {
            empty.text = if (q.isNotEmpty()) "「$q」に一致するアプリはありません" else "表示できるアプリがありません"
            empty.visibility = View.VISIBLE
        } else {
            empty.visibility = View.GONE
        }

        val sb = StringBuilder()
        sb.append("${items.size} 個のアプリ")
        if (snap.hasBattery) {
            val scope = if (onBatteryTotal != null) "・電池駆動中のみ" else ""
            sb.append(String.format(Locale.US, " ・ アプリ合計 %.0f mAh（前回のフル充電以降%s）", total, scope))
        } else if (snap.hasUsage) {
            sb.append(" ・ 直近24時間の使用時間順（mAh表示は未設定：タップして設定）")
        } else {
            sb.append("\n⚠ 使用状況へのアクセスが未許可です。タップして設定してください。")
        }
        snap.batteryError?.let { sb.append("\n⚠ ").append(it) }
        status.text = sb
    }

    private fun showSetup() {
        val pkg = packageName
        val commands = listOf("BATTERY_STATS", "DUMP", "PACKAGE_USAGE_STATS")
            .joinToString("\n") { "adb shell pm grant $pkg android.permission.$it" }
        val usage = if (BatteryRepo.hasUsageAccess(this)) "許可済み" else "未許可"
        val battery = if (BatteryRepo.hasBatteryPermission(this)) "許可済み" else "未許可"
        val msg = "■ 使用状況へのアクセス：$usage\n" +
            "アプリごとの使用時間の表示に必要です。下のボタンから設定画面で許可できます。\n\n" +
            "■ バッテリー統計（mAh）：$battery\n" +
            "Androidは通常のアプリにアプリ別の消費量を公開していないため、" +
            "PCから一度だけ次のコマンドを実行してください（root不要・再起動後も有効）。\n\n" +
            commands
        AlertDialog.Builder(this)
            .setTitle("セットアップ")
            .setMessage(msg)
            .setPositiveButton("使用状況へのアクセスを開く") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                } catch (e: Exception) {
                    Toast.makeText(this, "設定画面を開けませんでした", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("コマンドをコピー") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("adb", commands))
                Toast.makeText(this, "コピーしました", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("閉じる", null)
            .show()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val search = SearchView(actionBar?.themedContext ?: this)
        search.queryHint = "アプリ名・パッケージ名"
        search.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(text: String?): Boolean {
                search.clearFocus()
                return true
            }

            override fun onQueryTextChange(text: String?): Boolean {
                val t = text ?: ""
                if (t != query) {
                    query = t
                    render()
                }
                return true
            }
        })
        val searchItem = menu.add(0, MENU_SEARCH, 0, "検索")
        searchItem.setIcon(android.R.drawable.ic_menu_search)
        searchItem.actionView = search
        searchItem.setShowAsAction(
            MenuItem.SHOW_AS_ACTION_IF_ROOM or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW
        )
        if (query.isNotEmpty()) {
            // 再生成時に検索語を復元する
            val restored = query
            searchItem.expandActionView()
            search.setQuery(restored, false)
            search.clearFocus()
        }

        menu.add(0, MENU_REFRESH, 1, "更新")
        menu.add(0, MENU_SORT, 2, "並び替え")
        menu.add(0, MENU_ON_BATTERY, 3, "電池駆動中のみ集計").setCheckable(true)
        menu.add(0, MENU_SYSTEM, 4, "システムアプリを表示").setCheckable(true)
        menu.add(0, MENU_SETUP, 5, "セットアップ")
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(MENU_SYSTEM)?.isChecked = showSystem
        menu.findItem(MENU_ON_BATTERY)?.let {
            val available = BatteryRepo.snapshot?.totalOnBatteryMah != null
            it.isEnabled = available
            it.isChecked = available && onBatteryOnly
        }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            MENU_REFRESH -> reload()
            MENU_SORT -> AlertDialog.Builder(this)
                .setTitle("並び替え")
                .setSingleChoiceItems(arrayOf("バッテリー使用量", "使用時間", "名前"), sort) { d, which ->
                    sort = which
                    savePrefs()
                    render()
                    d.dismiss()
                }
                .show()
            MENU_ON_BATTERY -> {
                onBatteryOnly = !onBatteryOnly
                savePrefs()
                render()
            }
            MENU_SYSTEM -> {
                showSystem = !showSystem
                savePrefs()
                render()
            }
            MENU_SETUP -> showSetup()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private inner class AppAdapter : BaseAdapter() {
        private var items: List<AppEntry> = emptyList()
        private var useMah = false
        private var totalMah = 0.0
        private var mahOf: (AppEntry) -> Double = { 0.0 }
        private var maxValue = 1.0
        private val icons = HashMap<String, Drawable>()

        fun set(
            newItems: List<AppEntry>,
            showMah: Boolean,
            total: Double,
            mahSelector: (AppEntry) -> Double,
        ) {
            items = newItems
            useMah = showMah
            totalMah = total
            mahOf = mahSelector
            maxValue = if (useMah) {
                newItems.maxOfOrNull(mahOf) ?: 0.0
            } else {
                (newItems.maxOfOrNull { it.fgMs } ?: 0L).toDouble()
            }
            if (maxValue <= 0.0) maxValue = 1.0
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): AppEntry = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.item_app, parent, false)
            val e = items[position]

            val icon = icons.getOrPut(e.pkg) {
                try {
                    packageManager.getApplicationIcon(e.pkg)
                } catch (ex: Exception) {
                    packageManager.defaultActivityIcon
                }
            }
            v.findViewById<ImageView>(R.id.icon).setImageDrawable(icon)
            v.findViewById<TextView>(R.id.name).text = e.label

            val time = "使用 " + formatDuration(e.fgMs)
            val value = v.findViewById<TextView>(R.id.value)
            val sub = v.findViewById<TextView>(R.id.sub)
            val ratio: Double
            if (useMah) {
                val mah = mahOf(e)
                value.text = String.format(Locale.US, "%.1f mAh", mah)
                val pct = if (totalMah > 0) mah / totalMah * 100 else 0.0
                sub.text = String.format(Locale.US, "%.1f%% ・ %s", pct, time)
                ratio = mah / maxValue
            } else {
                value.text = formatDuration(e.fgMs)
                sub.text = e.pkg
                ratio = e.fgMs / maxValue
            }
            v.findViewById<ProgressBar>(R.id.bar).progress = (ratio * 1000).toInt().coerceIn(0, 1000)
            return v
        }
    }

    companion object {
        private const val SORT_BATTERY = 0
        private const val SORT_TIME = 1
        private const val SORT_NAME = 2
        private const val MENU_REFRESH = 1
        private const val MENU_SORT = 2
        private const val MENU_SYSTEM = 3
        private const val MENU_SETUP = 4
        private const val MENU_SEARCH = 5
        private const val MENU_ON_BATTERY = 6
        private const val PREF_SORT = "sort"
        private const val PREF_SYSTEM = "show_system"
        private const val PREF_ON_BATTERY = "on_battery_only"
        private const val STATE_QUERY = "query"
    }
}
