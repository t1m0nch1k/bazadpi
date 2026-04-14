package com.example.bazadpi.service

import android.util.Log
import com.example.bazadpi.Constants
import com.example.bazadpi.network.DpiBypassStrategy
import com.example.bazadpi.network.IpPacket
import com.example.bazadpi.network.TcpPacket
import java.nio.ByteBuffer

class PacketProcessor {
    fun process(packet: ByteBuffer, length: Int): List<ByteBuffer> {
        val rawBytes = ByteArray(length)
        packet.get(rawBytes)
        val buf = ByteBuffer.wrap(rawBytes)

        return try {
            val ipPacket = IpPacket(buf)

            // Блокировка QUIC (UDP 443)
            if (ipPacket.protocol == 17) {
                val dstPort = ((rawBytes[ipPacket.headerLength].toInt() and 0xFF) shl 8) or
                        (rawBytes[ipPacket.headerLength + 1].toInt() and 0xFF)
                if (dstPort == 443) return emptyList()
            }

            if (ipPacket.version != 4) return listOf(ByteBuffer.wrap(rawBytes))

            if (ipPacket.protocol == 6) {
                val tcpPacket = TcpPacket(ipPacket, buf)

                // Если пришел Reset от провайдера — меняем тактику
                if (tcpPacket.isRst) {
                    DpiBypassStrategy.getNextStrategy()
                }

                if (tcpPacket.destPort in Constants.TELEGRAM_TCP_PORTS && tcpPacket.isTlsClientHello()) {
                    // Используем НОВЫЙ метод вместо fragmentClientHello
                    return DpiBypassStrategy.applyCurrent(buf, length)
                }
            }
            listOf(ByteBuffer.wrap(rawBytes))
        } catch (e: Exception) {
            listOf(ByteBuffer.wrap(rawBytes))
        }
    }
}