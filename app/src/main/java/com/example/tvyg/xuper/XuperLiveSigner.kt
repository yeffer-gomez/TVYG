package com.example.tvyg.xuper

/**
 * Firma `sign_o3` que exigen los CDN de directo de XuperPlugin.
 *
 * No es MD5 estándar: el plugin cambia cuatro constantes y la permutación de
 * palabras, y añade una sal fija al final del mensaje. Calcular un MD5 normal
 * produce un `sign2` que el CDN rechaza con 403, así que la tabla se reproduce
 * aquí tal cual (API 9, XuperPlugin 2.7.4).
 */
internal object XuperLiveSigner {

    private val salt = byteArrayOf(
        115, 97, 108, 116, 51, 51, 51, 51, 61, 52, -104, 13, 10, 21, 50, -55, -61, -126, 23, 8, -64
    )

    private val k = longArrayOf(
        3614090360, 3905402710, 606105819, 3250441966, 4118548399, 1200080426, 2821735955, 4249261313,
        1770035416, 2336552879, 4294925233, 2304563134, 1804603682, 4254626195, 2792965006, 1236535329,
        4129170786, 3225465664, 643717713, 3921069994, 3593408605, 38016083, 3634488961, 3889429448,
        568446438, 3275163606, 4107603335, 1163531501, 2850285829, 4243563512, 1735328473, 2368359562,
        4294588738, 2272392833, 1839030562, 4259657740, 2763975236, 1272893353, 4139469664, 3200236656,
        681279174, 3936430074, 3564056709, 76029189, 3654602809, 3871185381, 530742520, 3299628645,
        4096336452, 1126891415, 2878612391, 4237533241, 1700485571, 2399980690, 4293706877, 2240044497,
        1873313359, 4264355552, 2734768916, 1309151649, 4149444226, 3174756917, 765973179, 3951481745
    )

    private val shifts = intArrayOf(
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21
    )

    private val wordOrder = IntArray(64).also { order ->
        val firstRound = intArrayOf(10, 11, 12, 13, 14, 15, 6, 7, 8, 9, 0, 1, 2, 3, 4, 5)
        for (i in 0 until 64) {
            order[i] = when {
                i < 16 -> firstRound[i]
                i < 32 -> (5 * i + 1) % 16
                i < 48 -> (3 * i + 5) % 16
                else -> 7 * i % 16
            }
        }
    }

    private val initialState = intArrayOf(1732584193, -271733879, -1732584194, 271733878)

    /** Valor de la cabecera `sign2` para el instante dado, en milisegundos. */
    fun sign(token: String, startMomentMs: Long): String {
        val head = "token=$token&sign2_method=sign_o3&instance=0&start_moment=$startMomentMs"
            .toByteArray(Charsets.US_ASCII)
        val message = head + salt
        return digestHex(message)
    }

    private fun digestHex(message: ByteArray): String {
        val paddedLength = (message.size + 1 + ((56 - (message.size + 1) % 64 + 64) % 64) + 8)
        val data = ByteArray(paddedLength)
        message.copyInto(data)
        data[message.size] = 0x80.toByte()

        val low = (message.size.toLong() * 8L) and 0xffffffffL
        val high = message.size.toLong() / 536870912L
        val lengthOffset = message.size + 1 + ((56 - (message.size + 1) % 64 + 64) % 64)
        for (i in 0 until 4) {
            data[lengthOffset + i] = (low shr (8 * i)).toByte()
            data[lengthOffset + 4 + i] = (high shr (8 * i)).toByte()
        }

        val state = initialState.copyOf()
        var offset = 0
        while (offset < data.size) {
            compress(state, data, offset)
            offset += 64
        }

        val out = StringBuilder(32)
        for (word in state) {
            for (i in 0 until 4) {
                out.append(((word ushr (8 * i)) and 0xff).toString(16).padStart(2, '0'))
            }
        }
        return out.toString()
    }

    private fun compress(state: IntArray, block: ByteArray, offset: Int) {
        val m = IntArray(16) { i ->
            val p = offset + i * 4
            (block[p].toInt() and 0xff) or
                    ((block[p + 1].toInt() and 0xff) shl 8) or
                    ((block[p + 2].toInt() and 0xff) shl 16) or
                    ((block[p + 3].toInt() and 0xff) shl 24)
        }
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]

        for (i in 0 until 64) {
            val f = when {
                i < 16 -> b and c or (b.inv() and d)
                i < 32 -> d and b or (d.inv() and c)
                i < 48 -> b xor c xor d
                else -> c xor (b or d.inv())
            }
            val sum = (u(f) + u(a) + k[i] + u(m[wordOrder[i]])).toInt()
            val rotated = (sum shl shifts[i]) or (sum ushr (32 - shifts[i]))
            a = d
            d = c
            c = b
            b = b + rotated
        }

        state[0] += a
        state[1] += b
        state[2] += c
        state[3] += d
    }

    private fun u(value: Int): Long = value.toLong() and 0xffffffffL
}
