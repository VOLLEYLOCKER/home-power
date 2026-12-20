package ua.home.gridguard

object Modbus {
    fun crc(b: ByteArray, len: Int): Int {
        var c = 0xFFFF
        for (i in 0 until len) {
            c = c xor (b[i].toInt() and 0xFF)
            repeat(8) { c = if ((c and 1) != 0) (c ushr 1) xor 0xA001 else c ushr 1 }
        }
        return c and 0xFFFF
    }

    /** Запит «читати holding-регістри» (функція 3). */
    fun readRequest(slave: Int, start: Int, qty: Int): ByteArray {
        val f = ByteArray(8)
        f[0] = slave.toByte()
        f[1] = 3
        f[2] = (start shr 8).toByte()
        f[3] = (start and 0xFF).toByte()
        f[4] = (qty shr 8).toByte()
        f[5] = (qty and 0xFF).toByte()
        val c = crc(f, 6)
        f[6] = (c and 0xFF).toByte()
        f[7] = (c shr 8).toByte()
        return f
    }

    /**
     * Розбір відповіді. Модуль додає спереду 8 байтів 0x31.
     * Повертає null, якщо відповідь ще не повна; кидає виняток, якщо вона зіпсована.
     */
    fun parse(buf: ByteArray, slave: Int, qty: Int): IntArray? {
        var off = 0
        if (buf.size >= 8 && (0 until 8).all { buf[it] == 0x31.toByte() }) off = 8
        val need = off + 3 + 2 * qty + 2
        if (buf.size < need) return null
        if ((buf[off].toInt() and 0xFF) != slave || buf[off + 1].toInt() != 3 ||
            (buf[off + 2].toInt() and 0xFF) != 2 * qty
        ) throw IllegalStateException("неправильний заголовок")
        val body = buf.copyOfRange(off, need - 2)
        val got = (buf[need - 2].toInt() and 0xFF) or ((buf[need - 1].toInt() and 0xFF) shl 8)
        if (crc(body, body.size) != got) throw IllegalStateException("помилка CRC")
        return IntArray(qty) { i ->
            ((buf[off + 3 + 2 * i].toInt() and 0xFF) shl 8) or (buf[off + 4 + 2 * i].toInt() and 0xFF)
        }
    }
}
