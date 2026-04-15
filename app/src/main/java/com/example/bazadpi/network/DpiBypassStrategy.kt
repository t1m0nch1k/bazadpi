package com.example.bazadpi.network

import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder

object DpiBypassStrategy {
    private const val TAG = "BAZA_DPI"

    // Переменная, которая хранит номер текущей попытки
    private var currentStrategyIndex = 0

    // Список тактик (ссылки на функции ниже)
    private val strategies = listOf(
        ::strategyFakeAndSplit,
        ::strategyDisorder,
        ::strategySimpleSplit
    )

    // Тот самый метод, который ты вызываешь из сервиса
    fun getNextStrategy() {
        currentStrategyIndex = (currentStrategyIndex + 1) % strategies.size
        Log.w(TAG, "ВНИМАНИЕ: Стратегия изменена на №$currentStrategyIndex")
    }

    // Метод, который вызывается из PacketProcessor
    fun applyCurrent(buffer: ByteBuffer, length: Int): List<ByteBuffer> {
        return strategies[currentStrategyIndex](buffer, length)
    }

    // --- Реализация самих функций ---
    
    /**
     * Стратегия 1: Fake SNI + Split
     * Создает фейковый TLS Client Hello пакет с TTL=2, затем отправляет оригинальный пакет
     */
    private fun strategyFakeAndSplit(buffer: ByteBuffer, length: Int): List<ByteBuffer> {
        val resultPackets = mutableListOf<ByteBuffer>()
        
        // Создаем копию оригинального пакета для модификации
        val originalBytes = ByteArray(length)
        buffer.position(0)
        buffer.get(originalBytes)
        val originalPacket = ByteBuffer.wrap(originalBytes)
        originalPacket.order(ByteOrder.BIG_ENDIAN)
        
        // Парсим IP заголовок
        val ipHeaderLen = (originalPacket.get(0).toInt() and 0x0F) * 4
        val totalLength = originalPacket.getShort(2).toInt() and 0xFFFF
        val protocol = originalPacket.get(9).toInt() and 0xFF
        
        // Проверяем что это IPv4 TCP пакет
        if (originalPacket.get(0).toInt() shr 4 != 4 || protocol != 6) {
            return listOf(buffer.apply { limit(length) })
        }
        
        // Получаем IP адреса
        val srcIp = ByteArray(4) { originalPacket.get(12 + it) }
        val dstIp = ByteArray(4) { originalPacket.get(16 + it) }
        
        // Парсим TCP заголовок
        val tcpHeaderLen = ((originalPacket.get(ipHeaderLen + 12).toInt() shr 4) and 0x0F) * 4
        val tcpSeq = originalPacket.getInt(ipHeaderLen + 4).toLong() and 0xFFFFFFFFL
        
        // Создаем фейковый пакет с поддельным TLS Client Hello
        val fakePacket = createFakeTlsPacket(
            srcIp = srcIp,
            dstIp = dstIp,
            tcpSeq = tcpSeq,
            ipHeaderLen = ipHeaderLen,
            tcpHeaderLen = tcpHeaderLen,
            originalTotalLength = totalLength
        )
        
        if (fakePacket != null) {
            resultPackets.add(fakePacket)
        }
        
        // Модифицируем оригинальный пакет: изменяем первые байты payload чтобы нарушить сигнатуру
        val dataStart = ipHeaderLen + tcpHeaderLen
        if (dataStart < originalBytes.size) {
            // Сдвигаем первый байт payload (0x16 -> что-то другое)
            // Это ломает сигнатуру TLS для DPI, но при реассемблировании браузер получит правильный пакет
            originalBytes[dataStart] = (originalBytes[dataStart].toInt() xor 0x01).toByte()
        }
        
        // Пересчитываем checksum для модифицированного пакета
        recalculateIpAndTcpChecksum(originalBytes, ipHeaderLen, tcpHeaderLen, srcIp, dstIp)
        
        resultPackets.add(ByteBuffer.wrap(originalBytes))
        
        return resultPackets
    }

    /**
     * Стратегия 2: Disorder (Out-of-Order)
     * Разделяет payload на две части и отправляет их в обратном порядке
     */
    private fun strategyDisorder(buffer: ByteBuffer, length: Int): List<ByteBuffer> {
        val resultPackets = mutableListOf<ByteBuffer>()
        
        val originalBytes = ByteArray(length)
        buffer.position(0)
        buffer.get(originalBytes)
        
        val packetBuf = ByteBuffer.wrap(originalBytes)
        packetBuf.order(ByteOrder.BIG_ENDIAN)
        
        val ipHeaderLen = (packetBuf.get(0).toInt() and 0x0F) * 4
        val tcpHeaderLen = ((packetBuf.get(ipHeaderLen + 12).toInt() shr 4) and 0x0F) * 4
        val dataStart = ipHeaderLen + tcpHeaderLen
        val payloadLength = length - dataStart
        
        // Минимальный размер payload для разделения
        if (payloadLength < 10) {
            return listOf(ByteBuffer.wrap(originalBytes))
        }
        
        // Разделяем payload пополам (или чуть меньше для первого сегмента)
        val splitPoint = payloadLength / 2
        
        val srcIp = ByteArray(4) { packetBuf.get(12 + it) }
        val dstIp = ByteArray(4) { packetBuf.get(16 + it) }
        val originalSeq = packetBuf.getInt(ipHeaderLen + 4).toLong() and 0xFFFFFFFFL
        
        // Пакет 2: вторая половина payload (отправляется первой - Out of Order)
        val packet2Bytes = ByteArray(ipHeaderLen + tcpHeaderLen + (payloadLength - splitPoint))
        System.arraycopy(originalBytes, 0, packet2Bytes, 0, ipHeaderLen + tcpHeaderLen)
        System.arraycopy(originalBytes, dataStart + splitPoint, packet2Bytes, dataStart, payloadLength - splitPoint)
        
        val packet2Buf = ByteBuffer.wrap(packet2Bytes)
        packet2Buf.order(ByteOrder.BIG_ENDIAN)
        
        // Устанавливаем новый sequence number для второго пакета
        packet2Buf.putInt(ipHeaderLen + 4, (originalSeq + splitPoint).toInt())
        packet2Buf.putShort(2, packet2Bytes.size.toShort()) // Обновляем total length
        
        // Пересчитываем checksum для пакета 2
        recalculateIpAndTcpChecksum(packet2Bytes, ipHeaderLen, tcpHeaderLen, srcIp, dstIp)
        
        // Пакет 1: первая половина payload (отправляется второй)
        val packet1Bytes = ByteArray(ipHeaderLen + tcpHeaderLen + splitPoint)
        System.arraycopy(originalBytes, 0, packet1Bytes, 0, ipHeaderLen + tcpHeaderLen)
        System.arraycopy(originalBytes, dataStart, packet1Bytes, dataStart, splitPoint)
        
        val packet1Buf = ByteBuffer.wrap(packet1Bytes)
        packet1Buf.order(ByteOrder.BIG_ENDIAN)
        
        packet1Buf.putInt(ipHeaderLen + 4, originalSeq.toInt())
        packet1Buf.putShort(2, packet1Bytes.size.toShort())
        
        // Пересчитываем checksum для пакета 1
        recalculateIpAndTcpChecksum(packet1Bytes, ipHeaderLen, tcpHeaderLen, srcIp, dstIp)
        
        // Отправляем в порядке: P2 (вторая часть), затем P1 (первая часть) - Out of Order!
        resultPackets.add(packet2Buf)
        resultPackets.add(packet1Buf)
        
        return resultPackets
    }

    /**
     * Стратегия 3: Simple Split
     * Простая фрагментация на мелкие пакеты
     */
    private fun strategySimpleSplit(buffer: ByteBuffer, length: Int): List<ByteBuffer> {
        val resultPackets = mutableListOf<ByteBuffer>()
        
        val originalBytes = ByteArray(length)
        buffer.position(0)
        buffer.get(originalBytes)
        
        val packetBuf = ByteBuffer.wrap(originalBytes)
        packetBuf.order(ByteOrder.BIG_ENDIAN)
        
        val ipHeaderLen = (packetBuf.get(0).toInt() and 0x0F) * 4
        val tcpHeaderLen = ((packetBuf.get(ipHeaderLen + 12).toInt() shr 4) and 0x0F) * 4
        val headerTotal = ipHeaderLen + tcpHeaderLen
        val payloadLength = length - headerTotal
        
        // Размер фрагмента (небольшой для обхода DPI)
        val fragmentSize = 3
        
        if (payloadLength <= fragmentSize) {
            return listOf(ByteBuffer.wrap(originalBytes))
        }
        
        val srcIp = ByteArray(4) { packetBuf.get(12 + it) }
        val dstIp = ByteArray(4) { packetBuf.get(16 + it) }
        var currentSeq = packetBuf.getInt(ipHeaderLen + 4).toLong() and 0xFFFFFFFFL
        
        var offset = 0
        while (offset < payloadLength) {
            val remaining = payloadLength - offset
            val currentFragmentSize = minOf(fragmentSize, remaining)
            
            val fragmentBytes = ByteArray(headerTotal + currentFragmentSize)
            System.arraycopy(originalBytes, 0, fragmentBytes, 0, headerTotal)
            System.arraycopy(originalBytes, headerTotal + offset, fragmentBytes, headerTotal, currentFragmentSize)
            
            val fragmentBuf = ByteBuffer.wrap(fragmentBytes)
            fragmentBuf.order(ByteOrder.BIG_ENDIAN)
            
            fragmentBuf.putInt(ipHeaderLen + 4, currentSeq.toInt())
            fragmentBuf.putShort(2, fragmentBytes.size.toShort())
            
            recalculateIpAndTcpChecksum(fragmentBytes, ipHeaderLen, tcpHeaderLen, srcIp, dstIp)
            
            resultPackets.add(fragmentBuf)
            
            currentSeq += currentFragmentSize
            offset += currentFragmentSize
        }
        
        return resultPackets
    }
    
    /**
     * Создает фейковый TLS Client Hello пакет с TTL=2
     */
    private fun createFakeTlsPacket(
        srcIp: ByteArray,
        dstIp: ByteArray,
        tcpSeq: Long,
        ipHeaderLen: Int,
        tcpHeaderLen: Int,
        originalTotalLength: Int
    ): ByteBuffer? {
        // Фейковый TLS Client Hello (минимальный валидный)
        // TLS Record: Content Type 0x16 (Handshake), Version 0x0301 (TLS 1.0), Length
        // Handshake: Type 0x01 (Client Hello), Length, Version, Random, Session ID, Cipher Suites...
        val fakeTlsPayload = byteArrayOf(
            0x16.toByte(), // Content Type: Handshake
            0x03.toByte(), 0x01.toByte(), // Version: TLS 1.0
            0x00.toByte(), 0x20.toByte(), // Length: 32 bytes
            
            0x01.toByte(), // Handshake Type: Client Hello
            0x00.toByte(), 0x00.toByte(), 0x1C.toByte(), // Length: 28
            0x03.toByte(), 0x03.toByte(), // Version: TLS 1.2
            
            // Random (32 bytes) - используем нули для простоты
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            0x00.toByte(), 0x00.toByte(), 0x00.toByte(), 0x00.toByte(),
            
            0x00.toByte(), // Session ID Length: 0
            
            // Cipher Suites (минимальный набор)
            0x00.toByte(), 0x02.toByte(), // Length: 2
            0x13.toByte(), 0x01.toByte()  // TLS_AES_128_GCM_SHA256
        )
        
        val totalLength = ipHeaderLen + tcpHeaderLen + fakeTlsPayload.size
        
        val fakePacket = ByteBuffer.allocate(totalLength)
        fakePacket.order(ByteOrder.BIG_ENDIAN)
        
        // Копируем заголовки из оригинального пакета
        // Но нам нужно создать новые заголовки правильно
        
        // IP Header (версия 4, IHL=5, TOS=0, Total Length, ID, Flags/Fragment Offset, TTL=2, Protocol=TCP)
        fakePacket.put(0, ((4 shl 4) or 5).toByte()) // Version + IHL
        fakePacket.put(1, 0x00) // TOS
        fakePacket.putShort(2, totalLength.toShort()) // Total Length
        fakePacket.putShort(4, 0x0000) // Identification
        fakePacket.putShort(6, 0x0000) // Flags + Fragment Offset
        fakePacket.put(8, 2) // TTL = 2 (важно для Fake пакета!)
        fakePacket.put(9, 6) // Protocol: TCP
        fakePacket.putShort(10, 0) // Checksum (будет пересчитан)
        fakePacket.put(srcIp) // Source IP
        fakePacket.put(dstIp) // Destination IP
        
        // TCP Header
        val tcpStart = ipHeaderLen
        // Порт 443 (HTTPS) - берем из контекста или ставим дефолтный
        fakePacket.putShort(tcpStart, 443.toShort()) // Source Port
        fakePacket.putShort(tcpStart + 2, 443.toShort()) // Dest Port
        fakePacket.putInt(tcpStart + 4, tcpSeq.toInt()) // Sequence Number
        fakePacket.putInt(tcpStart + 8, 0) // Acknowledgment Number
        fakePacket.put(tcpStart + 12, ((tcpHeaderLen / 4) shl 4).toByte()) // Data Offset + Reserved
        fakePacket.put(tcpStart + 13, 0x18) // Flags: PSH + ACK
        fakePacket.putShort(tcpStart + 14, 65535.toShort()) // Window Size
        fakePacket.putShort(tcpStart + 16, 0) // Checksum (будет пересчитан)
        fakePacket.putShort(tcpStart + 18, 0) // Urgent Pointer
        
        // Копируем фейковый TLS payload
        fakePacket.position(tcpStart + tcpHeaderLen)
        fakePacket.put(fakeTlsPayload)
        
        fakePacket.flip()
        
        // Пересчитываем checksums
        recalculateIpAndTcpChecksum(fakePacket.array(), ipHeaderLen, tcpHeaderLen, srcIp, dstIp)
        
        return fakePacket
    }
    
    /**
     * Пересчитывает IP и TCP checksum после модификации пакета
     */
    private fun recalculateIpAndTcpChecksum(
        packet: ByteArray,
        ipHeaderLen: Int,
        tcpHeaderLen: Int,
        srcIp: ByteArray,
        dstIp: ByteArray
    ) {
        // Пересчет IP checksum
        putShort(packet, 10, 0)
        var ipSum = 0L
        for (i in 0 until ipHeaderLen step 2) {
            ipSum += getUShort(packet, i).toLong()
        }
        while (ipSum shr 16 != 0L) {
            ipSum = (ipSum and 0xFFFF) + (ipSum shr 16)
        }
        putShort(packet, 10, (ipSum.inv() and 0xFFFF).toInt())
        
        // Пересчет TCP checksum (с псевдозаголовком)
        val tcpStart = ipHeaderLen
        val tcpLength = packet.size - tcpStart
        
        putShort(packet, tcpStart + 16, 0)
        var tcpSum = 0L
        
        // Псевдозаголовок
        for (i in 0..3 step 2) {
            tcpSum += ((srcIp[i].toInt() and 0xFF shl 8) or (srcIp[i + 1].toInt() and 0xFF)).toLong()
            tcpSum += ((dstIp[i].toInt() and 0xFF shl 8) or (dstIp[i + 1].toInt() and 0xFF)).toLong()
        }
        tcpSum += 6 // Protocol TCP
        tcpSum += tcpLength
        
        // TCP сегмент
        for (i in 0 until tcpLength step 2) {
            if (i + 1 < tcpLength) {
                tcpSum += getUShort(packet, tcpStart + i).toLong()
            } else {
                tcpSum += ((packet[tcpStart + i].toInt() and 0xFF) shl 8).toLong()
            }
        }
        
        while (tcpSum shr 16 != 0L) {
            tcpSum = (tcpSum and 0xFFFF) + (tcpSum shr 16)
        }
        putShort(packet, tcpStart + 16, (tcpSum.inv() and 0xFFFF).toInt())
    }
    
    private fun getUShort(data: ByteArray, offset: Int): Int {
        return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
    }
    
    private fun putShort(data: ByteArray, offset: Int, value: Int) {
        data[offset] = ((value shr 8) and 0xFF).toByte()
        data[offset + 1] = (value and 0xFF).toByte()
    }
}