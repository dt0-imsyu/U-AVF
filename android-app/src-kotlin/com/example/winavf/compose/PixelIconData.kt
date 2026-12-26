package com.example.winavf.compose

// Pixel icons extracted from the OpenAVF Nothing OS 3.0 design (16x16 grid).
internal object PixelIconData {
    val RECTS: Map<String, List<FloatArray>> = mapOf(
        "plus" to listOf(floatArrayOf(7.0f, 2.0f, 2.0f, 12.0f), floatArrayOf(2.0f, 7.0f, 12.0f, 2.0f)),
        "play" to listOf(floatArrayOf(4.0f, 2.0f, 2.0f, 12.0f), floatArrayOf(6.0f, 4.0f, 2.0f, 8.0f), floatArrayOf(8.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(10.0f, 6.0f, 2.0f, 4.0f), floatArrayOf(12.0f, 7.0f, 2.0f, 2.0f)),
        "gear" to listOf(floatArrayOf(7.0f, 1.0f, 2.0f, 3.0f), floatArrayOf(7.0f, 12.0f, 2.0f, 3.0f), floatArrayOf(1.0f, 7.0f, 3.0f, 2.0f), floatArrayOf(12.0f, 7.0f, 3.0f, 2.0f), floatArrayOf(3.0f, 3.0f, 2.0f, 2.0f), floatArrayOf(11.0f, 3.0f, 2.0f, 2.0f), floatArrayOf(3.0f, 11.0f, 2.0f, 2.0f), floatArrayOf(11.0f, 11.0f, 2.0f, 2.0f), floatArrayOf(5.0f, 5.0f, 6.0f, 2.0f), floatArrayOf(5.0f, 9.0f, 6.0f, 2.0f), floatArrayOf(5.0f, 7.0f, 2.0f, 2.0f), floatArrayOf(9.0f, 7.0f, 2.0f, 2.0f)),
        "live" to listOf(floatArrayOf(2.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(12.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(5.0f, 6.0f, 2.0f, 4.0f), floatArrayOf(9.0f, 6.0f, 2.0f, 4.0f), floatArrayOf(7.0f, 7.0f, 2.0f, 2.0f)),
        "pkg" to listOf(floatArrayOf(3.0f, 2.0f, 10.0f, 2.0f), floatArrayOf(2.0f, 4.0f, 2.0f, 9.0f), floatArrayOf(12.0f, 4.0f, 2.0f, 9.0f), floatArrayOf(3.0f, 12.0f, 10.0f, 2.0f), floatArrayOf(6.0f, 6.0f, 4.0f, 2.0f), floatArrayOf(7.0f, 8.0f, 2.0f, 2.0f)),
        "refresh" to listOf(floatArrayOf(4.0f, 2.0f, 8.0f, 2.0f), floatArrayOf(2.0f, 4.0f, 2.0f, 5.0f), floatArrayOf(12.0f, 4.0f, 2.0f, 3.0f), floatArrayOf(4.0f, 12.0f, 8.0f, 2.0f), floatArrayOf(12.0f, 9.0f, 2.0f, 3.0f), floatArrayOf(10.0f, 5.0f, 4.0f, 2.0f)),
        "disk" to listOf(floatArrayOf(2.0f, 3.0f, 12.0f, 2.0f), floatArrayOf(2.0f, 11.0f, 12.0f, 2.0f), floatArrayOf(2.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(12.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(5.0f, 7.0f, 2.0f, 2.0f), floatArrayOf(9.0f, 7.0f, 2.0f, 2.0f)),
        "clock" to listOf(floatArrayOf(5.0f, 2.0f, 6.0f, 2.0f), floatArrayOf(5.0f, 12.0f, 6.0f, 2.0f), floatArrayOf(2.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(12.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(7.0f, 5.0f, 2.0f, 4.0f), floatArrayOf(9.0f, 7.0f, 2.0f, 2.0f)),
        "back" to listOf(floatArrayOf(9.0f, 2.0f, 2.0f, 2.0f), floatArrayOf(7.0f, 4.0f, 2.0f, 2.0f), floatArrayOf(5.0f, 6.0f, 2.0f, 4.0f), floatArrayOf(7.0f, 10.0f, 2.0f, 2.0f), floatArrayOf(9.0f, 12.0f, 2.0f, 2.0f)),
        "chev" to listOf(floatArrayOf(3.0f, 5.0f, 2.0f, 2.0f), floatArrayOf(5.0f, 7.0f, 2.0f, 2.0f), floatArrayOf(7.0f, 9.0f, 2.0f, 2.0f), floatArrayOf(9.0f, 7.0f, 2.0f, 2.0f), floatArrayOf(11.0f, 5.0f, 2.0f, 2.0f)),
        "cpu" to listOf(floatArrayOf(4.0f, 4.0f, 8.0f, 8.0f), floatArrayOf(6.0f, 1.0f, 1.5f, 2.0f), floatArrayOf(9.0f, 1.0f, 1.5f, 2.0f), floatArrayOf(6.0f, 13.0f, 1.5f, 2.0f), floatArrayOf(9.0f, 13.0f, 1.5f, 2.0f), floatArrayOf(1.0f, 6.0f, 2.0f, 1.5f), floatArrayOf(1.0f, 9.0f, 2.0f, 1.5f), floatArrayOf(13.0f, 6.0f, 2.0f, 1.5f), floatArrayOf(13.0f, 9.0f, 2.0f, 1.5f)),
        "display" to listOf(floatArrayOf(2.0f, 2.0f, 12.0f, 2.0f), floatArrayOf(2.0f, 9.0f, 12.0f, 2.0f), floatArrayOf(2.0f, 4.0f, 2.0f, 5.0f), floatArrayOf(12.0f, 4.0f, 2.0f, 5.0f), floatArrayOf(7.0f, 11.0f, 2.0f, 2.0f), floatArrayOf(5.0f, 13.0f, 6.0f, 2.0f)),
        "mouse" to listOf(floatArrayOf(5.0f, 2.0f, 6.0f, 2.0f), floatArrayOf(4.0f, 4.0f, 2.0f, 8.0f), floatArrayOf(10.0f, 4.0f, 2.0f, 8.0f), floatArrayOf(5.0f, 12.0f, 6.0f, 2.0f), floatArrayOf(7.0f, 5.0f, 2.0f, 3.0f)),
        "sound" to listOf(floatArrayOf(2.0f, 6.0f, 3.0f, 4.0f), floatArrayOf(5.0f, 4.0f, 2.0f, 8.0f), floatArrayOf(7.0f, 2.0f, 2.0f, 12.0f), floatArrayOf(11.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(13.0f, 3.0f, 2.0f, 10.0f)),
        "folder" to listOf(floatArrayOf(2.0f, 3.0f, 5.0f, 2.0f), floatArrayOf(2.0f, 5.0f, 12.0f, 2.0f), floatArrayOf(2.0f, 7.0f, 2.0f, 6.0f), floatArrayOf(12.0f, 7.0f, 2.0f, 6.0f), floatArrayOf(2.0f, 11.0f, 12.0f, 2.0f)),
        "net" to listOf(floatArrayOf(2.0f, 4.0f, 12.0f, 2.0f), floatArrayOf(4.0f, 7.0f, 8.0f, 2.0f), floatArrayOf(6.0f, 10.0f, 4.0f, 2.0f), floatArrayOf(7.0f, 13.0f, 2.0f, 2.0f)),
        "more" to listOf(floatArrayOf(2.0f, 7.0f, 2.5f, 2.5f), floatArrayOf(6.75f, 7.0f, 2.5f, 2.5f), floatArrayOf(11.5f, 7.0f, 2.5f, 2.5f)),
        "menu" to listOf(floatArrayOf(2.0f, 3.0f, 12.0f, 2.0f), floatArrayOf(2.0f, 7.0f, 12.0f, 2.0f), floatArrayOf(2.0f, 11.0f, 12.0f, 2.0f)),
        "check" to listOf(floatArrayOf(2.0f, 8.0f, 2.0f, 2.0f), floatArrayOf(4.0f, 10.0f, 2.0f, 2.0f), floatArrayOf(6.0f, 10.0f, 2.0f, 2.0f), floatArrayOf(8.0f, 8.0f, 2.0f, 2.0f), floatArrayOf(10.0f, 6.0f, 2.0f, 2.0f), floatArrayOf(12.0f, 4.0f, 2.0f, 2.0f)),
        "warn" to listOf(floatArrayOf(7.0f, 2.0f, 2.0f, 7.0f), floatArrayOf(7.0f, 11.0f, 2.0f, 2.0f)),
        "scan" to listOf(floatArrayOf(6.0f, 6.0f, 4.0f, 4.0f)),
        "info" to listOf(floatArrayOf(7.0f, 3.0f, 2.0f, 2.0f), floatArrayOf(7.0f, 7.0f, 2.0f, 6.0f)),
        "chat" to listOf(floatArrayOf(2.0f, 3.0f, 12.0f, 2.0f), floatArrayOf(2.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(12.0f, 5.0f, 2.0f, 6.0f), floatArrayOf(2.0f, 9.0f, 12.0f, 2.0f), floatArrayOf(4.0f, 11.0f, 2.0f, 2.0f)),
        "shield" to listOf(floatArrayOf(3.0f, 2.0f, 10.0f, 2.0f), floatArrayOf(3.0f, 4.0f, 2.0f, 5.0f), floatArrayOf(11.0f, 4.0f, 2.0f, 5.0f), floatArrayOf(5.0f, 9.0f, 2.0f, 2.0f), floatArrayOf(9.0f, 9.0f, 2.0f, 2.0f), floatArrayOf(7.0f, 11.0f, 2.0f, 2.0f)),
        "lock" to listOf(floatArrayOf(5.0f, 2.0f, 6.0f, 2.0f), floatArrayOf(5.0f, 4.0f, 2.0f, 3.0f), floatArrayOf(9.0f, 4.0f, 2.0f, 3.0f), floatArrayOf(3.0f, 7.0f, 10.0f, 7.0f)),
        "phone" to listOf(floatArrayOf(4.0f, 1.0f, 8.0f, 2.0f), floatArrayOf(4.0f, 3.0f, 2.0f, 10.0f), floatArrayOf(10.0f, 3.0f, 2.0f, 10.0f), floatArrayOf(4.0f, 13.0f, 8.0f, 2.0f), floatArrayOf(7.0f, 11.0f, 2.0f, 1.0f)),
    )
}
