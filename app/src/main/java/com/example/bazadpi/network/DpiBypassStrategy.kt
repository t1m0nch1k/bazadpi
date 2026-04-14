package com.example.bazadpi.network

import android.util.Log
import java.nio.ByteBuffer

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
    private fun strategyFakeAndSplit(buffer: ByteBuffer, length: Int): List<ByteBuffer> {
        // Код с фейковым пакетом Google
        return listOf(buffer.apply { limit(length) }) // Заглушка, вставь сюда логику фейка
    }

    private fun strategyDisorder(buffer: ByteBuffer, length: Int): List<ByteBuffer> {
        // Код с отправкой P2 раньше P1
        return listOf(buffer.apply { limit(length) })
    }

    private fun strategySimpleSplit(buffer: ByteBuffer, length: Int): List<ByteBuffer> {
        // Простой разрез
        return listOf(buffer.apply { limit(length) })
    }
}