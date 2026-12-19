package uz.soginch.tarjimon

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.Spanned
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

class MainActivity : Activity() {
    private val YEL = Color.parseColor("#ffd400")
    private val rainbow = intArrayOf(
        Color.parseColor("#ff3b30"), Color.parseColor("#ff9500"), Color.parseColor("#ffd400"),
        Color.parseColor("#34c759"), Color.parseColor("#00c7ff"), Color.parseColor("#af52de"))
    private val langs = linkedMapOf("O‘zbekcha" to "uz", "Русский" to "ru", "English" to "en")
    private val S = mapOf(
        "uz" to mapOf("key" to "Gemini API kaliti", "to" to "Qaysi tilga (video tilini o‘zi aniqlaydi)",
            "ui" to "Interfeys tili", "start" to "Boshlash", "stop" to "To‘xtatish",
            "ready" to "Boshlash tugmasini bosing", "nokey" to "Avval API kalitni kiriting",
            "conn" to "Ulanmoqda...", "ok" to "Ulandi. Videoni qo‘ying.", "err" to "Xato",
            "perm" to "Ovoz yozib olish ruxsati kerak", "nocap" to "Bu qurilmada ovozni olish ruxsati ochilmadi",
            "hint" to "Videoning o‘z ovozini pasaytiring, shunda tarjima yaxshi eshitiladi."),
        "ru" to mapOf("key" to "Ключ Gemini API", "to" to "На какой язык (язык видео определяется сам)",
            "ui" to "Язык интерфейса", "start" to "Начать", "stop" to "Остановить",
            "ready" to "Нажмите «Начать»", "nokey" to "Сначала введите ключ API",
            "conn" to "Подключение...", "ok" to "Подключено. Включайте видео.", "err" to "Ошибка",
            "perm" to "Нужно разрешение на запись звука", "nocap" to "На этом устройстве не открылось разрешение на захват звука",
            "hint" to "Уменьшите громкость самого видео, чтобы перевод был слышнее."),
        "en" to mapOf("key" to "Gemini API key", "to" to "Translate to (video language is detected)",
            "ui" to "Interface language", "start" to "Start", "stop" to "Stop",
            "ready" to "Press Start", "nokey" to "Enter the API key first",
            "conn" to "Connecting...", "ok" to "Connected. Play your video.", "err" to "Error",
            "perm" to "Audio recording permission is required", "nocap" to "Audio capture permission could not open on this device",
            "hint" to "Lower the video's own volume so the translation is easier to hear."))
    private var ui = "uz"
    private fun t(k: String) = S[ui]!![k]!!

    private lateinit var tvKey: TextView
    private lateinit var tvTo: TextView
    private lateinit var tvUi: TextView
    private lateinit var tvHint: TextView
    private lateinit var keyIn: EditText
    private lateinit var langSp: Spinner
    private lateinit var uiSp: Spinner
    private lateinit var btn: Button
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private var lastStatus = "ready"

    private fun label(color: Int = Color.WHITE, size: Float = 14f) = TextView(this).apply {
        setTextColor(color); textSize = size
        setPadding(0, 20, 0, 6)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("s", MODE_PRIVATE)
        ui = prefs.getString("ui", "uz") ?: "uz"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(40, 40, 40, 30)
        }
        val title = TextView(this).apply {
            val name = "Sog‘inch Tarjimon"
            val sp = SpannableString(name)
            for (i in name.indices) sp.setSpan(ForegroundColorSpan(rainbow[i % rainbow.size]), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text = sp; textSize = 30f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        }
        root.addView(title)

        tvUi = label(); root.addView(tvUi)
        uiSp = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, langs.keys.toList())
            setSelection(langs.values.indexOf(ui))
        }
        root.addView(uiSp)

        tvKey = label(); root.addView(tvKey)
        keyIn = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE); setSingleLine()
            setText(prefs.getString("key", ""))
        }
        root.addView(keyIn)

        tvTo = label(); root.addView(tvTo)
        langSp = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, langs.keys.toList())
            setSelection(prefs.getInt("to", 0))
        }
        root.addView(langSp)

        btn = Button(this).apply {
            setTextColor(Color.BLACK); setBackgroundColor(YEL); textSize = 20f
            typeface = Typeface.DEFAULT_BOLD; isFocusable = true
            setOnFocusChangeListener { v, f -> v.setBackgroundColor(if (f) Color.WHITE else YEL) }
            setOnClickListener { if (Bus.running) stopService(Intent(this@MainActivity, TranslatorService::class.java)) else start() }
        }
        root.addView(btn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 30 })

        status = label(Color.WHITE, 15f); root.addView(status)
        tvHint = label(Color.GRAY, 12f); root.addView(tvHint)
        log = TextView(this).apply { setTextColor(Color.WHITE); textSize = 20f }
        scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#1a1a1a")); addView(log); setPadding(20, 20, 20, 20) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = 16 })
        setContentView(root)

        uiSp.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                ui = langs.values.toList()[pos]
                prefs.edit().putString("ui", ui).apply()
                applyLang()
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        Bus.onStatus = { runOnUiThread { lastStatus = it; showStatus() } }
        Bus.onText = { s -> runOnUiThread { log.append(s); scroll.post { scroll.fullScroll(View.FOCUS_DOWN) } } }
        Bus.onStopped = { runOnUiThread { lastStatus = "ready"; applyLang() } }
        applyLang()
    }

    private fun applyLang() {
        tvKey.text = t("key"); tvTo.text = t("to"); tvUi.text = t("ui"); tvHint.text = t("hint")
        btn.text = if (Bus.running) t("stop") else t("start")
        showStatus()
    }

    private fun showStatus() {
        status.text = when {
            lastStatus.startsWith("err:") -> t("err") + ": " + lastStatus.drop(4)
            lastStatus in S["uz"]!!.keys -> t(lastStatus)
            else -> lastStatus
        }
        btn.text = if (Bus.running) t("stop") else t("start")
    }

    private fun start() {
        val k = keyIn.text.toString().trim()
        if (k.isEmpty()) { lastStatus = "nokey"; showStatus(); return }
        getSharedPreferences("s", MODE_PRIVATE).edit()
            .putString("key", k).putInt("to", langSp.selectedItemPosition).apply()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            val perms = if (Build.VERSION.SDK_INT >= 33)
                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
            else arrayOf(Manifest.permission.RECORD_AUDIO)
            requestPermissions(perms, 1)
            return
        }
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(mpm.createScreenCaptureIntent(), 2)
        } catch (e: Exception) { lastStatus = "nocap"; showStatus() }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else { lastStatus = "perm"; showStatus() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2 && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, TranslatorService::class.java)
                .putExtra("key", keyIn.text.toString().trim())
                .putExtra("lang", langs.values.toList()[langSp.selectedItemPosition])
                .putExtra("code", resultCode)
                .putExtra("data", data)
            startForegroundService(i)
            lastStatus = "conn"
            Bus.running = true
            applyLang()
        } else if (requestCode == 2) { lastStatus = "nocap"; showStatus() }
    }

    override fun onDestroy() {
        Bus.onStatus = null; Bus.onText = null; Bus.onStopped = null
        super.onDestroy()
    }
}
