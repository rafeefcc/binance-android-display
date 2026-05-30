package com.binancedisplay

import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )

        setContentView(R.layout.activity_settings)

        val prefs = getSharedPreferences("binance_prefs", MODE_PRIVATE)

        val etApiKey = findViewById<EditText>(R.id.etApiKey)
        val etSecretKey = findViewById<EditText>(R.id.etSecretKey)
        val etTelegramToken = findViewById<EditText>(R.id.etTelegramToken)
        val etTelegramChatId = findViewById<EditText>(R.id.etTelegramChatId)
        val etSymbols = findViewById<EditText>(R.id.etSymbols)
        val btnSave = findViewById<Button>(R.id.btnSave)

        etApiKey.setText(prefs.getString("api_key", ""))
        etSecretKey.setText(prefs.getString("secret_key", ""))
        etTelegramToken.setText(prefs.getString("telegram_token", ""))
        etTelegramChatId.setText(prefs.getString("telegram_chat_id", ""))
        etSymbols.setText(prefs.getString("symbols", "BTCUSDT,ETHUSDT,BNBUSDT"))

        btnSave.setOnClickListener {
            val symbols = etSymbols.text.toString().trim()
            if (symbols.isBlank()) {
                Toast.makeText(this, "Enter at least one coin pair", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            prefs.edit()
                .putString("api_key", etApiKey.text.toString().trim())
                .putString("secret_key", etSecretKey.text.toString().trim())
                .putString("telegram_token", etTelegramToken.text.toString().trim())
                .putString("telegram_chat_id", etTelegramChatId.text.toString().trim())
                .putString("symbols", symbols)
                .apply()

            Toast.makeText(this, "Saved. Restart app to apply coin changes.", Toast.LENGTH_LONG).show()
            finish()
        }
    }
}
