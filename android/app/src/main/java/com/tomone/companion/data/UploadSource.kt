package com.tomone.companion.data

import java.io.ByteArrayOutputStream
import java.io.InputStream

// Some document providers omit OpenableColumns.SIZE. The board requires a
// positive Content-Length, so read at most one byte past the allowed boundary.
internal fun InputStream.readBounded(limit: Int, tooLarge: String): ByteArray {
    val output = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val count = read(chunk, 0, minOf(chunk.size, limit - output.size() + 1))
        if (count < 0) break
        require(count > 0) { "读取文件中断，请重新选择" }
        require(output.size() + count <= limit) { tooLarge }
        output.write(chunk, 0, count)
    }
    require(output.size() > 0) { "文件为空，无法上传" }
    return output.toByteArray()
}
