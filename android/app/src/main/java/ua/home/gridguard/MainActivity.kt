package ua.home.gridguard

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private lateinit var statusV: TextView
    private lateinit var logV: TextView
    private lateinit var idE: EditText
    private lateinit var secE: EditText
    private lateinit var macE: EditText
    private lateinit var cutC: CheckBox

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val p = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(16))
        }
        statusV = TextView(this).apply { textSize = 18f; text = Shared.status }
        root.addView(statusV)

        fun label(t: String) = TextView(this).apply { text = t; textSize = 13f; setPadding(0, dp(12), 0, 0) }
        root.addView(label("Tuya Access ID"))
        idE = EditText(this).apply { setText(p.getString("tid", "")); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        root.addView(idE)
        root.addView(label("Tuya Access Secret"))
        secE = EditText(this).apply { setText(p.getString("tsec", "")); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        root.addView(secE)
        root.addView(label("Bluetooth-адреса модуля"))
        macE = EditText(this).apply { setText(p.getString("mac", "E8:88:6C:53:13:21")); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS }
        root.addView(macE)
        cutC = CheckBox(this).apply { text = "Вимикати розетки, коли зникає світло"; isChecked = p.getBoolean("autocut", true) }
        root.addView(cutC)

        root.addView(Button(this).apply { text = "Зберегти і запустити"; setOnClickListener { saveAndStart() } })
        root.addView(Button(this).apply { text = "Зупинити"; setOnClickListener { stopSvc() } })
        root.addView(Button(this).apply { text = "Не присипляти застосунок (рекомендую)"; setOnClickListener { batteryOpt() } })

        logV = TextView(this).apply { textSize = 12f; setPadding(0, dp(16), 0, 0) }
        root.addView(logV)

        setContentView(ScrollView(this).apply {
            addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
    }

    override fun onResume() {
        super.onResume()
        h.post(object : Runnable {
            override fun run() {
                statusV.text = Shared.status
                logV.text = Shared.logText()
                h.postDelayed(this, 1000)
            }
        })
    }

    override fun onPause() {
        h.removeCallbacksAndMessages(null)
        super.onPause()
    }

    private fun saveAndStart() {
        getSharedPreferences("cfg", Context.MODE_PRIVATE).edit()
            .putString("tid", idE.text.toString().trim())
            .putString("tsec", secE.text.toString().trim())
            .putString("mac", macE.text.toString().trim())
            .putBoolean("autocut", cutC.isChecked)
            .putBoolean("run", true)
            .apply()
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1) else startSvc()
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        startSvc()
    }

    private fun startSvc() {
        startForegroundService(Intent(this, BridgeService::class.java))
    }

    private fun stopSvc() {
        getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putBoolean("run", false).apply()
        stopService(Intent(this, BridgeService::class.java))
    }

    private fun batteryOpt() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }
}
