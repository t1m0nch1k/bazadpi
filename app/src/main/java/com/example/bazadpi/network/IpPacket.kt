package com.example.bazadpi.network

import java.nio.ByteBuffer
import java.nio.ByteOrder

class IpPacket(val buffer: ByteBuffer) {
    init {
        // Убеждаемся, что порядок байтов правильный для сети
        buffer.order(ByteOrder.BIG_ENDIAN)
    }

    val version: Int get() = (buffer.get(0).toInt() shr 4) and 0x0F
    val headerLength: Int get() = (buffer.get(0).toInt() and 0x0F) * 4
    val protocol: Int get() = buffer.get(9).toInt() and 0xFF
    val totalLength: Int get() = buffer.getShort(2).toInt() and 0xFFFF

    // Безопасное получение IP без изменения позиции буфера
    val sourceIp: ByteArray get() = ByteArray(4).also {
        for (i in 0..3) it[i] = buffer.get(12 + i)
    }
    val destIp: ByteArray get() = ByteArray(4).also {
        for (i in 0..3) it[i] = buffer.get(16 + i)
    }

    fun setTotalLength(len: Int) {
        buffer.putShort(2, len.toShort())
    }

    fun recalculateChecksum() {
        buffer.putShort(10, 0)
        var sum = 0L
        // Считаем сумму по 16-битным словам
        for (i in 0 until headerLength step 2) {
            sum += buffer.getShort(i).toInt() and 0xFFFF
        }
        // Складываем переносы
        while (sum shr 16 != 0L) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        // Инвертируем результат
        buffer.putShort(10, (sum.inv() and 0xFFFF).toShort())
    }
}