package com.gamebooster.v1

import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*

object Sh {
    fun su(cmd: String): String = try {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val o = p.inputStream.bufferedReader().readText().trim()
        p.waitFor(); o
    } catch (e: Exception) { "ERR: ${e.message}" }
}

class T(val key: String, val title: String, val desc: String, val apply: (Boolean) -> String)

class Gauge(ctx: Context) : View(ctx) {
    private var pct = 0f
    private var big = "…"
    private var small = ""
    private val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0xFF12233A.toInt() }
    private val fgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8FA3BF.toInt(); textAlign = Paint.Align.CENTER }
    fun set(p: Float, b: String, s: String) {
        big = b; small = s
        ValueAnimator.ofFloat(pct, p).apply { duration = 600; addUpdateListener { pct = it.animatedValue as Float; invalidate() } }.start()
    }
    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f; val cy = height / 2f
        val sw = 16 * d; bgP.strokeWidth = sw; fgP.strokeWidth = sw
        val r = minOf(width, height) / 2f - sw
        val rect = RectF(cx - r, cy - r, cx + r, cy + r)
        fgP.shader = SweepGradient(cx, cy, intArrayOf(0xFF00E5FF.toInt(), 0xFF2962FF.toInt(), 0xFF7C3AED.toInt(), 0xFF7C3AED.toInt()),
            floatArrayOf(0f, .4f, .75f, 1f)).also { it.setLocalMatrix(Matrix().apply { postRotate(135f, cx, cy) }) }
        c.drawArc(rect, 135f, 270f, false, bgP)
        c.drawArc(rect, 135f, 270f * pct / 100f, false, fgP)
        tp.textSize = 40 * d; sp.textSize = 13 * d
        c.drawText(big, cx, cy + 8 * d, tp)
        c.drawText(small, cx, cy + 32 * d, sp)
    }
}

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private lateinit var gauge: Gauge
    private lateinit var tvBat: TextView
    private lateinit var tvSto: TextView
    private lateinit var tvRoot: TextView
    private lateinit var tvLog: TextView
    private lateinit var tvMon: TextView
    private lateinit var gamesBox: LinearLayout
    private val toggles = mutableMapOf<String, Switch>()
    private val pages = mutableListOf<View>()
    private val tabs = mutableListOf<TextView>()
    private var silent = false
    private var rootOk = false

    private val CY = 0x22D3FF
    private val MUTED = 0x8FA3BF
    private val GOV = "/sys/devices/system/cpu/cpu*/cpufreq/scaling_governor"

    private fun sw(on: Boolean, a: String, b: String) = Sh.su(if (on) a else b)

    private val tg: List<T> by lazy {
        listOf(
            T("cpu", "CPU: режим Performance", "Макс. производительность процессора", ::setPerf),
            T("hz", "Фиксация 120 Гц", "Плавная картинка без скачков герцовки") { on ->
                sw(on, "settings put system min_refresh_rate 120; settings put system peak_refresh_rate 120; settings put secure miui_refresh_rate 120",
                    "settings delete system min_refresh_rate; settings delete system peak_refresh_rate; settings delete secure miui_refresh_rate")
                if (on) "Экран: 120 Гц зафиксирован" else "Экран: частота по умолчанию"
            },
            T("anim", "Отключить анимации", "Быстрее отклик интерфейса") { on ->
                val v = if (on) "0" else "1.0"
                Sh.su("settings put global window_animation_scale $v; settings put global transition_animation_scale $v; settings put global animator_duration_scale $v")
                if (on) "Анимации выключены" else "Анимации включены"
            },
            T("dnd", "Не беспокоить", "Уведомления не сбивают игру") { on ->
                Sh.su("settings put global zen_mode ${if (on) 1 else 0}"); if (on) "Не беспокоить: вкл" else "Не беспокоить: выкл"
            },
            T("bright", "Отключить автояркость", "Яркость не прыгает во время игры") { on ->
                Sh.su("settings put system screen_brightness_mode ${if (on) 0 else 1}"); if (on) "Автояркость выкл" else "Автояркость вкл"
            },
            T("awake", "Экран не гаснет при зарядке", "Удобно играть с кабелем") { on ->
                Sh.su("settings put global stay_on_while_plugged_in ${if (on) 7 else 0}"); if (on) "Экран не гаснет при зарядке" else "Обычный тайм-аут экрана"
            },
            T("gps", "Отключить геолокацию", "Меньше фоновой нагрузки и нагрева") { on ->
                Sh.su("settings put secure location_mode ${if (on) 0 else 3}"); if (on) "Геолокация выкл" else "Геолокация вкл"
            },
            T("dns", "Быстрый DNS (Cloudflare)", "Private DNS 1.1.1.1, часто меньше задержка") { on ->
                sw(on, "settings put global private_dns_mode hostname; settings put global private_dns_specifier one.one.one.one",
                    "settings put global private_dns_mode opportunistic")
                if (on) "DNS: Cloudflare 1.1.1.1" else "DNS: автоматический"
            },
            T("lowlat", "Wi-Fi Low Latency", "Режим низкой задержки Wi-Fi") { on ->
                "Wi-Fi low-latency: " + Sh.su("cmd wifi force-low-latency-mode ${if (on) "enabled" else "disabled"}").ifBlank { "ок" }.take(60)
            }
        )
    }
    private val boostKeys = listOf("cpu", "hz", "anim", "dnd", "lowlat")

    private fun setPerf(on: Boolean): String {
        if (on) {
            if (prefs.getString("govs", null) == null)
                prefs.edit().putString("govs", Sh.su("for f in $GOV; do echo \"\$f=\$(cat \$f)\"; done")).apply()
            Sh.su("for f in $GOV; do echo performance > \$f; done; cmd power set-fixed-performance-mode-enabled true")
            val now = Sh.su("cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor")
            return if (now.trim() == "performance") "CPU: performance ✓" else "CPU: ядро не дало сменить режим (сейчас: ${now.take(40)})"
        }
        val sb = StringBuilder()
        (prefs.getString("govs", "") ?: "").lines().forEach { l ->
            val p = l.split("="); if (p.size == 2 && p[1].isNotBlank()) sb.append("echo ${p[1]} > ${p[0]};")
        }
        Sh.su(sb.toString() + "cmd power set-fixed-performance-mode-enabled false")
        prefs.edit().remove("govs").apply()
        return "CPU: режим восстановлен"
    }

    // ---------- helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun col(rgb: Int) = rgb or (0xFF shl 24)
    private fun bg(b: () -> Unit) { Thread { b() }.start() }
    private fun log(s: String) = ui.post { tvLog.text = "• $s\n" + tvLog.text.toString().take(1500) }

    private fun tv(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun h(t: String) = tv(t.uppercase(), 12f, col(CY), true).apply { letterSpacing = 0.12f; setPadding(dp(4), dp(8), 0, dp(6)) }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xE60F1B2E.toInt(), 0xE6091322.toInt())).apply {
            cornerRadius = dp(18).toFloat(); setStroke(dp(1), col(0x1F3A5C)) }
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    private fun gradBtn(b: Button, c1: Int, c2: Int) {
        b.setTextColor(Color.WHITE); b.typeface = Typeface.DEFAULT_BOLD; b.isAllCaps = false
        b.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(c1, c2)).apply { cornerRadius = dp(14).toFloat() }
    }
    private fun btn(t: String, c1: Int, c2: Int, hh: Int = 52, onClick: () -> Unit) = Button(this).apply {
        text = t; textSize = 15f; gradBtn(this, c1, c2)
        layoutParams = LinearLayout.LayoutParams(-1, dp(hh)).apply { bottomMargin = dp(10) }
        setOnClickListener { onClick() }
    }
    private fun small(t: String, c1: Int, c2: Int, onClick: () -> Unit) = Button(this).apply {
        text = t; textSize = 13f; gradBtn(this, c1, c2)
        layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
        setOnClickListener { onClick() }
    }
    private fun rowOf(vararg b: Button) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        b.forEach { addView(it) }
    }
    private fun tool(t: String, f: () -> String) = small(t, col(0x0EA5E9), col(0x2563EB)) { bg { log(f()) } }

    private fun tile(label: String): Pair<LinearLayout, TextView> {
        val box = card().apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), 0, dp(3), dp(12)) } }
        val v = tv("…", 15f, col(CY), true).apply { gravity = Gravity.CENTER }
        box.addView(v); box.addView(tv(label, 11f, col(MUTED)).apply { gravity = Gravity.CENTER })
        return box to v
    }

    private fun row(t: T): View {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(7), 0, dp(7)) }
        val txt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        txt.addView(tv(t.title, 15f, Color.WHITE, true)); txt.addView(tv(t.desc, 12f, col(MUTED)))
        val s = Switch(this).apply { isChecked = prefs.getBoolean(t.key, false) }
        s.setOnCheckedChangeListener { _, on ->
            if (!silent) { prefs.edit().putBoolean(t.key, on).apply(); bg { log(t.apply(on)) } }
        }
        toggles[t.key] = s
        r.addView(txt); r.addView(s)
        return r
    }
    private fun group(title: String, keys: List<String>) = card().apply {
        addView(h(title)); tg.filter { it.key in keys }.forEach { addView(row(it)) }
    }

    private fun syncSwitch(key: String, on: Boolean) = ui.post {
        silent = true; toggles[key]?.isChecked = on; silent = false; prefs.edit().putBoolean(key, on).apply()
    }

    private fun page(build: (LinearLayout) -> Unit): ScrollView {
        val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(16)) }
        build(c)
        return ScrollView(this).apply { addView(c); isVerticalScrollBarEnabled = false }
    }

    private fun showPage(i: Int) {
        pages.forEachIndexed { j, p -> p.visibility = if (i == j) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { j, t -> t.setTextColor(if (i == j) col(CY) else col(MUTED)) }
    }

    // ---------- actions ----------
    private fun favs(): MutableSet<String> = HashSet(prefs.getStringSet("games", emptySet()) ?: emptySet())
    private fun label(p: String) = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString() } catch (e: Exception) { p }

    private fun freeMb(): Long {
        val mi = ActivityManager.MemoryInfo()
        (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.availMem / 1048576
    }

    private fun cleanRam(): String {
        val before = freeMb()
        val keep = favs().apply { add(packageName) }
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName?.let { keep.add(it) }
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')?.let { keep.add(it) }
        val pkgs = packageManager.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }.map { it.packageName }.filter { it !in keep }
        Sh.su(pkgs.joinToString("") { "am force-stop $it;" } + "sync; echo 3 > /proc/sys/vm/drop_caches")
        Thread.sleep(800)
        return "RAM: свободно $before → ${freeMb()} МБ, закрыто: ${pkgs.size}"
    }
    private fun cleanCache(): String { Sh.su("pm trim-caches 999G"); return "Кэш приложений очищен" }
    private fun storageOpt(): String { Sh.su("sm idle-maint run; sm fstrim"); return "Оптимизация хранилища (TRIM) запущена" }
    private fun artOpt(): String { Sh.su("cmd package bg-dexopt-job"); return "Оптимизация ART запущена (идёт в фоне)" }
    private fun restartUi(): String { Sh.su("pkill -f com.android.systemui"); return "SystemUI перезапущен" }

    private fun pingTest(): String {
        return try {
            val p = ProcessBuilder("ping", "-c", "4", "-W", "2", "1.1.1.1").redirectErrorStream(true).start()
            val o = p.inputStream.bufferedReader().readText(); p.waitFor()
            val m = Regex("=\\s*[\\d.]+/([\\d.]+)/").find(o)
            if (m != null) "Пинг до 1.1.1.1: ${m.groupValues[1]} мс" else "Пинг: нет ответа (проверь сеть)"
        } catch (e: Exception) { "Пинг: ошибка ${e.message}" }
    }

    private fun gameMode(pkg: String, mode: String) = "Game Mode ${label(pkg)}: $mode " + Sh.su("cmd game mode $mode $pkg").take(50)
    private fun compileGame(p: String) = bg {
        log("Компиляция ${label(p)} (speed)… до минуты")
        log(Sh.su("cmd package compile -m speed -f $p").take(60).ifBlank { "готово" })
    }

    private fun boostAll() = bg {
        log("🚀 FPS BOOST запущен")
        if (!rootOk) log("⚠ Root не получен — часть функций не сработает")
        log(cleanRam())
        tg.filter { it.key in boostKeys }.forEach { log(it.apply(true)); syncSwitch(it.key, true) }
        favs().forEach { log(gameMode(it, "performance")) }
        log(cleanCache()); log("✅ Готово. Запускай игру!")
        ui.post { updateStats() }
    }
    private fun resetAll() = bg {
        tg.forEach { log(it.apply(false)); syncSwitch(it.key, false) }
        favs().forEach { log(gameMode(it, "standard")) }
        log("↩ Профиль «Баланс»: всё по умолчанию")
    }
    private fun eco() = bg {
        tg.forEach { it.apply(false); syncSwitch(it.key, false) }
        Sh.su("settings put system min_refresh_rate 60; settings put system peak_refresh_rate 60")
        favs().forEach { Sh.su("cmd game mode battery $it") }
        log("🔋 Профиль «Эко»: 60 Гц, обычные режимы")
    }

    private fun addGame() = bg {
        val have = favs()
        val apps = packageManager.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != packageName && it.packageName !in have }
            .map { it.packageName to packageManager.getApplicationLabel(it).toString() }.sortedBy { it.second.lowercase() }
        ui.post {
            AlertDialog.Builder(this@MainActivity, android.R.style.Theme_Material_Dialog_Alert).setTitle("Добавить игру")
                .setItems(apps.map { it.second }.toTypedArray()) { _, i ->
                    prefs.edit().putStringSet("games", favs().apply { add(apps[i].first) }).apply(); renderGames()
                }.show()
        }
    }

    private fun launchGame(p: String) = bg {
        log("Подготовка ${label(p)}…"); log(cleanRam()); log(gameMode(p, "performance"))
        ui.post { packageManager.getLaunchIntentForPackage(p)?.let { startActivity(it) } }
    }

    private fun renderGames() {
        gamesBox.removeAllViews()
        val f = favs()
        if (f.isEmpty()) gamesBox.addView(tv("Пока пусто. Добавь игры — они не будут закрываться при очистке ОЗУ, а Game Mode включится сам.", 13f, col(MUTED)))
        f.sortedBy { label(it).lowercase() }.forEach { p ->
            val cd = card()
            cd.addView(tv(label(p), 17f, Color.WHITE, true)); cd.addView(tv(p, 11f, col(MUTED)))
            cd.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0)
                addView(small("▶ Запуск", col(0x7C3AED), col(0x2962FF)) { launchGame(p) })
                addView(small("⚡ ART", col(0x0EA5E9), col(0x2563EB)) { compileGame(p) })
                addView(small("✕", col(0x7F1D1D), col(0xB91C1C)) {
                    prefs.edit().putStringSet("games", favs().apply { remove(p) }).apply(); renderGames() })
            })
            gamesBox.addView(cd)
        }
    }

    private fun refreshMon() = bg {
        val s = """
            for c in /sys/devices/system/cpu/cpu[0-9]*; do echo "§(basename §c): §((§(cat §c/cpufreq/scaling_cur_freq 2>/dev/null || echo 0) / 1000)) МГц  §(cat §c/cpufreq/scaling_governor 2>/dev/null)"; done
            echo; for z in /sys/class/thermal/thermal_zone*; do echo "§(cat §z/type 2>/dev/null): §((§(cat §z/temp 2>/dev/null || echo 0) / 1000))°C"; done | head -10
        """.trimIndent().replace('§', '$')
        val o = Sh.su(s)
        ui.post { tvMon.text = if (o.isBlank()) "Нет данных (нужен root)" else o }
    }

    private fun updateStats() {
        val mi = ActivityManager.MemoryInfo()
        (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        val gb = 1073741824.0
        val used = mi.totalMem - mi.availMem
        gauge.set(used * 100f / mi.totalMem, "${(used * 100 / mi.totalMem)}%", "ОЗУ %.1f/%.1f ГБ".format(used / gb, mi.totalMem / gb))
        val b = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        tvBat.text = "${b?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0}% · %.1f°C".format((b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f)
        val st = StatFs(Environment.getDataDirectory().path)
        tvSto.text = "%.0f ГБ".format(st.availableBytes / 1e9)
        tvRoot.text = if (rootOk) "ROOT ✓" else "NO ROOT"
        tvRoot.setTextColor(if (rootOk) col(0x3DFF8A) else col(0xFF5C5C))
    }
    private val ticker = object : Runnable { override fun run() { updateStats(); ui.postDelayed(this, 2500) } }

    // ---------- UI ----------
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        prefs = getSharedPreferences("gb", MODE_PRIVATE)
        window.statusBarColor = Color.BLACK; window.navigationBarColor = col(0x070E1A)
        tvLog = tv("Готов к работе", 12f, col(0xC7D6EA)); tvMon = tv("Нажми «Обновить»", 12f, col(0xC7D6EA)).apply { typeface = Typeface.MONOSPACE }

        // HOME
        pages.add(page { c ->
            c.addView(ImageView(this).apply { setImageResource(R.drawable.logo); scaleType = ImageView.ScaleType.FIT_CENTER; layoutParams = LinearLayout.LayoutParams(-1, dp(170)) })
            gauge = Gauge(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(230)); setOnClickListener { boostAll() } }
            c.addView(gauge)
            val (t1, v1) = tile("БАТАРЕЯ"); val (t2, v2) = tile("СВОБОДНО"); val (t3, v3) = tile("ДОСТУП")
            tvBat = v1; tvSto = v2; tvRoot = v3
            c.addView(LinearLayout(this).apply { addView(t1); addView(t2); addView(t3) })
            c.addView(btn("🚀  FPS BOOST", col(0x00E5FF), col(0x2962FF), 64) { boostAll() })
            c.addView(h("Профили"))
            c.addView(rowOf(small("🔥 Игра", col(0xF97316), col(0xDC2626)) { boostAll() },
                small("⚖ Баланс", col(0x0EA5E9), col(0x2563EB)) { resetAll() }))
          
