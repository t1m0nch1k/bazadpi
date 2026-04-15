package com.example.bazadpi.service

import android.util.Log
import com.example.bazadpi.Constants
import com.example.bazadpi.network.DpiBypassStrategy
import com.example.bazadpi.network.IpPacket
import com.example.bazadpi.network.TcpPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PacketProcessor {
    fun process(packet: ByteBuffer, length: Int): List<ByteBuffer> {
        val rawBytes = ByteArray(length)
        packet.get(rawBytes)
        val buf = ByteBuffer.wrap(rawBytes)
        buf.order(ByteOrder.BIG_ENDIAN)

        return try {
            val ipPacket = IpPacket(buf)

            // Обрабатываем только IPv4 пакеты
            if (ipPacket.version != 4) {
                return listOf(ByteBuffer.wrap(rawBytes))
            }

            // Блокировка QUIC (UDP 443) - принудительный переход на TCP
            // Протокол 17 = UDP
            if (ipPacket.protocol == 17) {
                val dstPort = getUdpDestPort(rawBytes, ipPacket.headerLength)
                if (dstPort == 443) {
                    Log.d("BAZA", "DROP QUIC: UDP/443 заблокирован для перехода на TCP")
                    return emptyList() // Дропаем пакет - браузер перейдет на TCP
                }
                // Остальной UDP пропускаем без изменений
                return listOf(ByteBuffer.wrap(rawBytes))
            }

            // Обработка TCP пакетов
            if (ipPacket.protocol == 6) {
                val tcpPacket = TcpPacket(ipPacket, buf)

                // Если пришел Reset от провайдера — меняем тактику
                if (tcpPacket.isRst) {
                    Log.w("BAZA", "Получен RST флаг! Меняем стратегию обхода DPI...")
                    DpiBypassStrategy.getNextStrategy()
                    // Дропаем RST пакет чтобы соединение не разорвалось
                    return emptyList()
                }

                // Проверяем TLS Client Hello на портах 443, 5222 и других из списка
                if (tcpPacket.destPort in Constants.TELEGRAM_TCP_PORTS && tcpPacket.isTlsClientHello()) {
                    Log.d("BAZA", "TLS Client Hello обнаружен на порту ${tcpPacket.destPort}, применяем стратегию")
                    // Используем текущую стратегию обхода DPI
                    return DpiBypassStrategy.applyCurrent(buf, length)
                }
            }
            
            // Все остальные пакеты пропускаем без изменений
            listOf(ByteBuffer.wrap(rawBytes))
        } catch (e: Exception) {
            Log.e("BAZA", "Ошибка обработки пакета: ${e.message}")
            // В случае ошибки пропускаем пакет как есть
            listOf(ByteBuffer.wrap(rawBytes))
        }
    }
    
    /**
     * Получает порт назначения из UDP пакета
     */
    private fun getUdpDestPort(rawBytes: ByteArray, ipHeaderLen: Int): Int {
        if (rawBytes.size < ipHeaderLen + 4) return 0
        return ((rawBytes[ipHeaderLen + 2].toInt() and 0xFF) shl 8) or
                (rawBytes[ipHeaderLen + 3].toInt() and 0xFF)
    }
}