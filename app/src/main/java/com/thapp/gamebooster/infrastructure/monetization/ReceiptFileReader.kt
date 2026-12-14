package com.thapp.gamebooster.infrastructure.monetization

import java.io.ByteArrayOutputStream
import java.io.InputStream

object ReceiptFileReader {
    fun readBounded(input: InputStream, limitBytes: Int): ByteArray {
        require(limitBytes > 0)
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            check(output.size() + count <= limitBytes) { "Reward cache too large" }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}
