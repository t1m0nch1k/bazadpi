package com.example.bazadpi // Убрали лишнее .Constants в пути пакета

object Constants {
    // Порты из твоего конфига Zapret: --wf-tcp-out=80,443,1080,2053,2083,2087,2096,5222,8443
    val TELEGRAM_TCP_PORTS = setOf(80, 443, 1080, 2053, 2083, 2087, 2096, 5222, 8443)

    // UDP порты для QUIC (YouTube) и звонков (Telegram)
    val TELEGRAM_UDP_PORTS = setOf(80, 443, 50000, 50001, 50002)

    // Оставляем пустую проверку или расширенный список,
    // так как в MyVpnService мы теперь используем 0.0.0.0 (весь трафик)
    val TELEGRAM_SUBNETS = listOf(
        "91.108.4.0/22",
        "91.108.8.0/22",
        "91.108.56.0/22",
        "149.154.160.0/20",
        "149.154.164.0/22",
        "91.105.192.0/23",
        "185.76.151.0/24"
    )

    // Настройки VPN
    const val VPN_ADDRESS = "10.0.0.2"
    const val VPN_ROUTE = "0.0.0.0"

    // Важно: в Zapret часто используется MTU чуть меньше стандартного
    // чтобы пакеты с фейками точно пролазили в канал
    const val MTU = 1300

    const val BUFFER_SIZE = 32767
}