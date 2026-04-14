package com.example.bazadpi.network

import java.nio.ByteBuffer
import java.nio.ByteOrder

class TcpPacket(private val ipPacket: IpPacket, val buffer: ByteBuffer) {
    init {
        buffer.order(ByteOrder.BIG_ENDIAN)
    }

    // Смещение TCP заголовка относительно начала IP пакета
    private val tcpOffset = ipPacket.headerLength

    // Длина TCP заголовка (Data Offset)
    val headerLength: Int get() = ((buffer.get(tcpOffset + 12).toInt() shr 4) and 0x0F) * 4

    // Порт назначения
    val destPort: Int get() = buffer.getShort(tcpOffset + 2).toInt() and 0xFFFF

    // Порядковый номер (Sequence Number)
    val sequenceNumber: Long get() = buffer.getInt(tcpOffset + 4).toLong() and 0xFFFFFFFFL

    // Проверка на флаг RST (Reset) для детекции блокировок
    val isRst: Boolean get() = (buffer.get(tcpOffset + 13).toInt() and 0x04) != 0

    // Методы для изменения пакета «на лету»
    fun setSequenceNumber(seq: Long) {
        buffer.putInt(tcpOffset + 4, seq.toInt())
    }

    fun setFlags(flags: Int) {
        buffer.put(tcpOffset + 13, flags.toByte())
    }

    // Проверка, является ли пакет началом TLS соединения (Client Hello)
    fun isTlsClientHello(): Boolean {
        val dataOffset = tcpOffset + headerLength
        val payloadLen = ipPacket.totalLength - (tcpOffset + headerLength)
        if (payloadLen < 5) return false

        // 0x16 = Handshake, 0x01 = Client Hello
        return (buffer.get(dataOffset).toInt() and 0xFF == 0x16) &&
                (buffer.get(dataOffset + 5).toInt() and 0xFF == 0x01)
    }

    /**
     * Перерасчет контрольной суммы TCP (требует данных из IP заголовка — псевдозаголовок)
     */
    fun recalculateChecksum(srcIp: ByteArray, dstIp: ByteArray) {
        buffer.putShort(tcpOffset + 16, 0) // Обнуляем старую сумму

        val tcpLen = ipPacket.totalLength - tcpOffset
        var sum = 0L

        // Псевдозаголовок (IP адреса, протокол 6, длина TCP)
        for (i in 0..3 step 2) {
            sum += ((srcIp[i].toInt() and 0xFF shl 8) or (srcIp[i + 1].toInt() and 0xFF)).toLong()
            sum += ((dstIp[i].toInt() and 0xFF shl 8) or (dstIp[i + 1].toInt() and 0xFF)).toLong()
        }
        sum += 6L // Протокол TCP
        sum += tcpLen.toLong()

        // Суммируем сам TCP сегмент
        for (i in 0 until tcpLen step 2) {
            if (i + 1 < tcpLen) {
                sum += (buffer.getShort(tcpOffset + i).toInt() and 0xFFFF).toLong()
            } else {
                // Если нечетное количество байт
                sum += (buffer.get(tcpOffset + i).toInt() and 0xFF shl 8).toLong()
            }
        }

        // Финализация суммы (складываем переносы)
        while (sum shr 16 != 0L) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }

        buffer.putShort(tcpOffset + 16, (sum.inv() and 0xFFFF).toShort())
    }
}