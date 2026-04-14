package com.example.bazadpi.ui

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.example.bazadpi.R
import com.example.bazadpi.service.MyVpnService
import com.google.android.material.button.MaterialButton

class MainActivity : AppCompatActivity() {

    private var isVpnActive = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val btnStart = findViewById<MaterialButton>(R.id.btnStartVpn)
        val statusLabel = findViewById<TextView>(R.id.statusLabel)

        btnStart.setOnClickListener {
            if (!isVpnActive) {
                // Проверяем разрешение на VPN
                val intent = VpnService.prepare(this)
                if (intent != null) {
                    startActivityForResult(intent, 0)
                } else {
                    onActivityResult(0, Activity.RESULT_OK, null)
                }
            } else {
                stopVpnService()
                btnStart.text = "START"
                statusLabel.text = "СТАТУС: ОТКЛЮЧЕНО"
                statusLabel.setTextColor(0xFFFF5252.toInt())
                isVpnActive = false
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == Activity.RESULT_OK) {
            startVpnService()
            val btnStart = findViewById<MaterialButton>(R.id.btnStartVpn)
            val statusLabel = findViewById<TextView>(R.id.statusLabel)

            btnStart.text = "STOP"
            statusLabel.text = "СТАТУС: ЗАЩИЩЕНО"
            statusLabel.setTextColor(0xFF4CAF50.toInt())
            isVpnActive = true
        }
    }

    private fun startVpnService() {
        val intent = Intent(this, MyVpnService::class.java)
        intent.action = "START"
        startService(intent)
    }

    private fun stopVpnService() {
        val intent = Intent(this, MyVpnService::class.java)
        intent.action = "STOP"
        startService(intent)
    }
}