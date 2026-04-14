package com.example.bazadpi.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.bazadpi.Constants
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.*
import java.util.concurrent.TimeUnit
import com.example.bazadpi.network.DpiBypassStrategy

class MyVpnService : VpnService() {

    companion object {
        private const val TAG = "MyVpnService"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "vpn_channel"
        var isRunning = false
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    private val running = AtomicBoolean(false)
    private var readerThread: Thread? = null
    private lateinit var packetProcessor: PacketProcessor

    override fun onCreate() {
        super.onCreate()
        packetProcessor = PacketProcessor()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopVpn()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, createNotification())
        startVpn()

        // Запускаем проверку здоровья сразу после старта VPN
        startHealthCheck()

        return START_STICKY
    }

    // В MyVpnService.kt
    private fun startHealthCheck() {
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .build()

        Thread {
            while (running.get()) {
                try {
                    val request = Request.Builder().url("https://www.google.com/generate_204").build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) throw Exception()
                    }
                    Log.d("BAZA", "Интернет стабилен")
                } catch (e: Exception) {
                    Log.w("BAZA", "Обнаружена блокировка! Меняю стратегию...")
                    DpiBypassStrategy.getNextStrategy()
                }
                Thread.sleep(30000) // Проверка каждые 30 секунд
            }
        }.start()
    }

    private fun startVpn() {
        try {
            val builder = Builder()
                .setSession("BAZA DPI")
                .setMtu(1300)
                .addAddress(Constants.VPN_ADDRESS, 32)
                // Важно: добавляем системный DNS и публичный
                .addDnsServer("8.8.8.8")
                .addDnsServer("1.1.1.1")

            // 1. Перехватываем всё
            builder.addRoute("0.0.0.0", 0)

            // 2. Исключаем твоё приложение (ОБЯЗАТЕЛЬНО)
            builder.addDisallowedApplication(packageName)

            // 3. Исключаем Play Market и сервисы Google, чтобы они не ломались
            // (Они всё равно не заблокированы, пусть идут напрямую)
            try {
                builder.addDisallowedApplication("com.android.vending")
                builder.addDisallowedApplication("com.google.android.gms")
            } catch (e: Exception) {
                Log.e(TAG, "Не удалось исключить Google Services")
            }

            vpnInterface = builder.establish()

            running.set(true)
            isRunning = true
            startPacketLoop()
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка: ${e.message}")
            stopSelf()
        }
    }

    private fun startPacketLoop() {
        val fd = vpnInterface?.fileDescriptor ?: return
        val inputStream = FileInputStream(fd).channel // Используем каналы для скорости
        val outputStream = FileOutputStream(fd).channel

        readerThread = Thread {
            // Выделяем память вне кучи для лучшей производительности сетевых операций
            val packet = ByteBuffer.allocateDirect(Constants.BUFFER_SIZE)

            while (running.get()) {
                try {
                    packet.clear()
                    val length = inputStream.read(packet)

                    if (length <= 0) {
                        // Если данных нет, не нагружаем процессор на 100%
                        Thread.sleep(10)
                        continue
                    }

                    // Переключаем буфер в режим чтения
                    packet.flip()

                    // Создаем временную копию для процессора (так как process работает с массивом)
                    val heapBuffer = ByteBuffer.allocate(length)
                    heapBuffer.put(packet)
                    heapBuffer.flip()

                    // Обработка пакета
                    val resultPackets = packetProcessor.process(heapBuffer, length)

                    // Запись результатов обратно в TUN интерфейс
                    resultPackets.forEach { modifiedPacket ->
                        // Важно: убеждаемся, что мы читаем пакет с начала
                        modifiedPacket.rewind()
                        outputStream.write(modifiedPacket)
                    }

                } catch (e: Exception) {
                    if (running.get()) Log.e(TAG, "Ошибка цикла пакетов: ${e.message}")
                }
            }
        }.also {
            it.name = "BAZA-Packet-Reader"
            it.isDaemon = true
            it.start()
        }
    }

    private fun stopVpn() {
        running.set(false)
        isRunning = false
        readerThread?.interrupt()
        try { vpnInterface?.close() } catch (e: Exception) {}
        vpnInterface = null
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }

    private fun createNotification(): Notification {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "VPN Service", NotificationManager.IMPORTANCE_LOW)
            notificationManager.createNotificationChannel(channel)
        }

        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, MyVpnService::class.java).apply { action = "STOP" },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("BAZA DPI Активен")
            .setContentText("Обход блокировок включен")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .addAction(android.R.drawable.ic_delete, "Остановить", stopIntent)
            .setOngoing(true)
            .build()
    }
}