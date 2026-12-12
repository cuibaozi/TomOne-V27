package com.tomone.companion.cast

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 100% 纯 Kotlin 实现的松翰 SN73200M1N 硬件 JPEG 解码器专用编码器。
 *
 * 严格输出与 Pillow `progressive=False, optimize=False, subsampling=2` 字节级结构完全一致的
 * 256x128 Baseline YUV420 (SOF0) + 标准 Annex-K 霍夫曼表 JPEG，彻底绕开 Android Skia
 * 默认 `optimize_coding=true` / ICC / 4:4:4 导致松翰硬件 JPEG 解码器卡死复位的问题！
 *
 * 零外部依赖，可直接运行于 JVM 单元测试与 Android ART，单帧 256x128 编码 < 2ms。
 */
object BaselineYuv420JpegEncoder {
    const val WIDTH = 256
    const val HEIGHT = 128

    // Zigzag -> natural 8x8 index mapping
    private val ZIGZAG = intArrayOf(
        0, 1, 8, 16, 9, 2, 3, 10,
        17, 24, 32, 25, 18, 11, 4, 5,
        12, 19, 26, 33, 40, 48, 41, 34,
        27, 20, 13, 6, 7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36,
        29, 22, 15, 23, 30, 37, 44, 51,
        58, 59, 52, 45, 38, 31, 39, 46,
        53, 60, 61, 54, 47, 55, 62, 63,
    )

    // Exact Annex-K base quantization tables in zigzag order (matches Pillow quality=50)
    private val BASE_LUMA_ZZ = intArrayOf(
        16, 11, 12, 14, 12, 10, 16, 14,
        13, 14, 18, 17, 16, 19, 24, 40,
        26, 24, 22, 22, 24, 49, 35, 37,
        29, 40, 58, 51, 61, 60, 57, 51,
        56, 55, 64, 72, 92, 78, 64, 68,
        87, 69, 55, 56, 80, 109, 81, 87,
        95, 98, 103, 104, 103, 62, 77, 113,
        121, 112, 100, 120, 92, 101, 103, 99,
    )

    private val BASE_CHROMA_ZZ = intArrayOf(
        17, 18, 18, 24, 21, 24, 47, 26,
        26, 47, 99, 66, 56, 66, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99,
    )

    // Exact Annex-K Huffman tables (identical to Pillow optimize=False)
    private val DC_LUMA_BITS = intArrayOf(0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0)
    private val DC_LUMA_VALS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)

    private val AC_LUMA_BITS = intArrayOf(0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 125)
    private val AC_LUMA_VALS = intArrayOf(
        0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12,
        0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
        0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xA1, 0x08,
        0x23, 0x42, 0xB1, 0xC1, 0x15, 0x52, 0xD1, 0xF0,
        0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0A, 0x16,
        0x17, 0x18, 0x19, 0x1A, 0x25, 0x26, 0x27, 0x28,
        0x29, 0x2A, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39,
        0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
        0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59,
        0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
        0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79,
        0x7A, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
        0x8A, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98,
        0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7,
        0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4, 0xB5, 0xB6,
        0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3, 0xC4, 0xC5,
        0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2, 0xD3, 0xD4,
        0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA, 0xE1, 0xE2,
        0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9, 0xEA,
        0xF1, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8,
        0xF9, 0xFA,
    )

    private val DC_CHROMA_BITS = intArrayOf(0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0)
    private val DC_CHROMA_VALS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)

    private val AC_CHROMA_BITS = intArrayOf(0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 119)
    private val AC_CHROMA_VALS = intArrayOf(
        0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21,
        0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71,
        0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91,
        0xA1, 0xB1, 0xC1, 0x09, 0x23, 0x33, 0x52, 0xF0,
        0x15, 0x62, 0x72, 0xD1, 0x0A, 0x16, 0x24, 0x34,
        0xE1, 0x25, 0xF1, 0x17, 0x18, 0x19, 0x1A, 0x26,
        0x27, 0x28, 0x29, 0x2A, 0x35, 0x36, 0x37, 0x38,
        0x39, 0x3A, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
        0x49, 0x4A, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58,
        0x59, 0x5A, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
        0x69, 0x6A, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78,
        0x79, 0x7A, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
        0x88, 0x89, 0x8A, 0x92, 0x93, 0x94, 0x95, 0x96,
        0x97, 0x98, 0x99, 0x9A, 0xA2, 0xA3, 0xA4, 0xA5,
        0xA6, 0xA7, 0xA8, 0xA9, 0xAA, 0xB2, 0xB3, 0xB4,
        0xB5, 0xB6, 0xB7, 0xB8, 0xB9, 0xBA, 0xC2, 0xC3,
        0xC4, 0xC5, 0xC6, 0xC7, 0xC8, 0xC9, 0xCA, 0xD2,
        0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9, 0xDA,
        0xE2, 0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8, 0xE9,
        0xEA, 0xF2, 0xF3, 0xF4, 0xF5, 0xF6, 0xF7, 0xF8,
        0xF9, 0xFA,
    )

    // AAN 1D FDCT scale factors: cos(k*pi/16) * sqrt(2) for k=1..7
    private val AASF = floatArrayOf(
        1.0f, 1.3870398f, 1.3065630f, 1.1758756f,
        1.0f, 0.7856950f, 0.5411961f, 0.2758994f,
    )

    private class HuffTable(bits: IntArray, vals: IntArray) {
        val code = IntArray(256)
        val size = IntArray(256)

        init {
            var k = 0
            var c = 0
            for (len in 1..16) {
                val count = bits[len - 1]
                for (i in 0 until count) {
                    val sym = vals[k++]
                    code[sym] = c
                    size[sym] = len
                    c++
                }
                c = c shl 1
            }
        }
    }

    private val HUFF_DC_Y = HuffTable(DC_LUMA_BITS, DC_LUMA_VALS)
    private val HUFF_AC_Y = HuffTable(AC_LUMA_BITS, AC_LUMA_VALS)
    private val HUFF_DC_C = HuffTable(DC_CHROMA_BITS, DC_CHROMA_VALS)
    private val HUFF_AC_C = HuffTable(AC_CHROMA_BITS, AC_CHROMA_VALS)

    // Precomputed static header segment: SOF0(256x128 YUV420) + 4 standard Annex-K DHTs + SOS
    private val STATIC_SOF0_DHT_SOS: ByteArray = buildStaticTrailerHeaders()

    private fun buildStaticTrailerHeaders(): ByteArray {
        val out = ByteArray(19 + 33 + 183 + 33 + 183 + 14)
        var p = 0
        fun put(v: Int) { out[p++] = (v and 0xFF).toByte() }
        fun put16(v: Int) { put(v shr 8); put(v) }
        fun putDht(tcTh: Int, bits: IntArray, vals: IntArray) {
            put(0xFF); put(0xC4)
            put16(3 + 16 + vals.size)
            put(tcTh)
            for (b in bits) put(b)
            for (v in vals) put(v)
        }
        // SOF0: 8-bit, H=128, W=256, 3 comps: Y(2x2 Q0), Cb(1x1 Q1), Cr(1x1 Q1)
        put(0xFF); put(0xC0); put16(17)
        put(8)
        put16(HEIGHT)
        put16(WIDTH)
        put(3)
        put(1); put(0x22); put(0)
        put(2); put(0x11); put(1)
        put(3); put(0x11); put(1)

        // 4 standard Annex-K DHT markers (exact Pillow optimize=False order & lengths 31/181/31/181)
        putDht(0x00, DC_LUMA_BITS, DC_LUMA_VALS)
        putDht(0x10, AC_LUMA_BITS, AC_LUMA_VALS)
        putDht(0x01, DC_CHROMA_BITS, DC_CHROMA_VALS)
        putDht(0x11, AC_CHROMA_BITS, AC_CHROMA_VALS)

        // SOS: 3 components, Y->(0,0), Cb->(1,1), Cr->(1,1), Ss=0, Se=63, AhAl=0
        put(0xFF); put(0xDA); put16(12)
        put(3)
        put(1); put(0x00)
        put(2); put(0x11)
        put(3); put(0x11)
        put(0); put(63); put(0)
        return out
    }

    private class QuantTables(quality: Int) {
        val lumaZz = IntArray(64)
        val chromaZz = IntArray(64)
        val lumaInv = FloatArray(64)    // indexed by natural 8x8 position
        val chromaInv = FloatArray(64)  // indexed by natural 8x8 position

        init {
            val q = quality.coerceIn(10, 95)
            val scale = if (q < 50) 5000 / q else 200 - 2 * q
            for (zz in 0 until 64) {
                val ql = ((BASE_LUMA_ZZ[zz] * scale + 50) / 100).coerceIn(1, 255)
                val qc = ((BASE_CHROMA_ZZ[zz] * scale + 50) / 100).coerceIn(1, 255)
                lumaZz[zz] = ql
                chromaZz[zz] = qc
                val nat = ZIGZAG[zz]
                val u = nat shr 3
                val v = nat and 7
                val denom = 8.0f * AASF[u] * AASF[v]
                lumaInv[nat] = 1.0f / (ql * denom)
                chromaInv[nat] = 1.0f / (qc * denom)
            }
        }
    }

    private val quantCache = arrayOfNulls<QuantTables>(101)

    private fun getQuant(quality: Int): QuantTables {
        val q = quality.coerceIn(10, 95)
        var t = quantCache[q]
        if (t == null) {
            t = QuantTables(q)
            quantCache[q] = t
        }
        return t
    }

    /**
     * 可复用的每线程编码工作区（零每帧堆分配）。
     */
    class Scratch {
        val yPlane = FloatArray(WIDTH * HEIGHT)
        val cbPlane = FloatArray(WIDTH * HEIGHT)
        val crPlane = FloatArray(WIDTH * HEIGHT)
        val block = FloatArray(64)
        val qBlock = IntArray(64)
        var out = ByteArray(16384)
        var pos = 0
        var bitBuf = 0
        var bitCount = 0

        fun resetOut() {
            pos = 0
            bitBuf = 0
            bitCount = 0
        }

        fun ensureCapacity(extra: Int) {
            if (pos + extra > out.size) {
                out = out.copyOf(out.size * 2)
            }
        }

        fun writeByte(b: Int) {
            ensureCapacity(2)
            out[pos++] = (b and 0xFF).toByte()
        }

        fun writeBytes(src: ByteArray) {
            ensureCapacity(src.size)
            System.arraycopy(src, 0, out, pos, src.size)
            pos += src.size
        }

        fun writeBits(bits: Int, len: Int) {
            var b = bitBuf
            var n = bitCount + len
            b = (b shl len) or (bits and ((1 shl len) - 1))
            while (n >= 8) {
                n -= 8
                val byteVal = (b shr n) and 0xFF
                ensureCapacity(2)
                out[pos++] = byteVal.toByte()
                if (byteVal == 0xFF) {
                    out[pos++] = 0x00 // JPEG byte stuffing
                }
            }
            bitBuf = b and ((1 shl n) - 1)
            bitCount = n
        }

        fun flushBits() {
            if (bitCount > 0) {
                val pad = 8 - bitCount
                writeBits((1 shl pad) - 1, pad)
            }
        }
    }

    private val threadScratch = ThreadLocal.withInitial { Scratch() }

    /**
     * 自动降质直到满足 `<= maxBytes`（单 SPI 包 <= 5800B 保证 15fps 零丢帧，静态图 <= 12000B）。
     */
    fun encodeArgbFitMaxBytes(
        argbPixels: IntArray,
        initQuality: Int = 60,
        maxBytes: Int = 5800,
    ): ByteArray {
        require(argbPixels.size >= WIDTH * HEIGHT) { "Expected ${WIDTH * HEIGHT} ARGB pixels" }
        val scratch = threadScratch.get()!!
        // Convert ARGB -> BT.601 level-shifted Y, Cb, Cr once across quality retries
        val yP = scratch.yPlane
        val cbP = scratch.cbPlane
        val crP = scratch.crPlane
        for (i in 0 until WIDTH * HEIGHT) {
            val px = argbPixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val y = ((77 * r + 150 * g + 29 * b + 128) shr 8) - 128
            val cb = (-43 * r - 85 * g + 128 * b + 128) shr 8
            val cr = (128 * r - 107 * g - 21 * b + 128) shr 8
            yP[i] = y.coerceIn(-128, 127).toFloat()
            cbP[i] = cb.coerceIn(-128, 127).toFloat()
            crP[i] = cr.coerceIn(-128, 127).toFloat()
        }

        var q = initQuality.coerceIn(24, 90)
        while (true) {
            encodePreparedYcc(scratch, q)
            if (scratch.pos <= maxBytes || q <= 24) {
                return scratch.out.copyOf(scratch.pos)
            }
            q = (q - 10).coerceAtLeast(24)
        }
    }

    /**
     * 按固定质量编码 256x128 ARGB 像素数组。
     */
    fun encodeArgb(argbPixels: IntArray, quality: Int = 65): ByteArray {
        return encodeArgbFitMaxBytes(argbPixels, initQuality = quality, maxBytes = 64000)
    }

    private fun encodePreparedYcc(s: Scratch, quality: Int) {
        val qt = getQuant(quality)
        s.resetOut()

        // 1. SOI + APP0 (JFIF 1.1)
        s.writeByte(0xFF); s.writeByte(0xD8)
        s.writeByte(0xFF); s.writeByte(0xE0)
        s.writeByte(0x00); s.writeByte(0x10)
        s.writeByte('J'.code); s.writeByte('F'.code); s.writeByte('I'.code); s.writeByte('F'.code); s.writeByte(0x00)
        s.writeByte(0x01); s.writeByte(0x01)
        s.writeByte(0x00)
        s.writeByte(0x00); s.writeByte(0x01)
        s.writeByte(0x00); s.writeByte(0x01)
        s.writeByte(0x00); s.writeByte(0x00)

        // 2. DQT 0 (Luma) & DQT 1 (Chroma)
        s.writeByte(0xFF); s.writeByte(0xDB); s.writeByte(0x00); s.writeByte(0x43); s.writeByte(0x00)
        for (i in 0 until 64) s.writeByte(qt.lumaZz[i])
        s.writeByte(0xFF); s.writeByte(0xDB); s.writeByte(0x00); s.writeByte(0x43); s.writeByte(0x01)
        for (i in 0 until 64) s.writeByte(qt.chromaZz[i])

        // 3. SOF0 + 4 standard Annex-K DHTs + SOS
        s.writeBytes(STATIC_SOF0_DHT_SOS)

        // 4. Encode 16x8 = 128 16x16 YUV420 MCUs (Y0, Y1, Y2, Y3, Cb, Cr)
        var prevDcY = 0
        var prevDcCb = 0
        var prevDcCr = 0
        val yP = s.yPlane
        val cbP = s.cbPlane
        val crP = s.crPlane
        val blk = s.block

        for (mcuY in 0 until HEIGHT step 16) {
            for (mcuX in 0 until WIDTH step 16) {
                // Y0 (top-left), Y1 (top-right), Y2 (bottom-left), Y3 (bottom-right)
                for (by in 0..1) {
                    val baseY = mcuY + by * 8
                    for (bx in 0..1) {
                        val baseX = mcuX + bx * 8
                        var bi = 0
                        for (r in 0 until 8) {
                            val rowOff = (baseY + r) * WIDTH + baseX
                            for (c in 0 until 8) {
                                blk[bi++] = yP[rowOff + c]
                            }
                        }
                        prevDcY = encodeBlock(s, blk, qt.lumaInv, prevDcY, HUFF_DC_Y, HUFF_AC_Y)
                    }
                }

                // Cb (2x2 box-averaged 8x8)
                run {
                    var bi = 0
                    for (r in 0 until 8) {
                        val r0 = (mcuY + r * 2) * WIDTH + mcuX
                        val r1 = r0 + WIDTH
                        for (c in 0 until 8) {
                            val cc = c * 2
                            blk[bi++] = 0.25f * (cbP[r0 + cc] + cbP[r0 + cc + 1] + cbP[r1 + cc] + cbP[r1 + cc + 1])
                        }
                    }
                    prevDcCb = encodeBlock(s, blk, qt.chromaInv, prevDcCb, HUFF_DC_C, HUFF_AC_C)
                }

                // Cr (2x2 box-averaged 8x8)
                run {
                    var bi = 0
                    for (r in 0 until 8) {
                        val r0 = (mcuY + r * 2) * WIDTH + mcuX
                        val r1 = r0 + WIDTH
                        for (c in 0 until 8) {
                            val cc = c * 2
                            blk[bi++] = 0.25f * (crP[r0 + cc] + crP[r0 + cc + 1] + crP[r1 + cc] + crP[r1 + cc + 1])
                        }
                    }
                    prevDcCr = encodeBlock(s, blk, qt.chromaInv, prevDcCr, HUFF_DC_C, HUFF_AC_C)
                }
            }
        }

        // 5. Pad final partial byte with 1-bits + EOI
        s.flushBits()
        s.writeByte(0xFF); s.writeByte(0xD9)
    }

    /**
     * Exact IJG AAN float 8x8 FDCT + quantization + Annex-K Huffman entropy coding.
     */
    private fun encodeBlock(
        s: Scratch,
        data: FloatArray,
        invQuant: FloatArray,
        prevDc: Int,
        dcHuff: HuffTable,
        acHuff: HuffTable,
    ): Int {
        // Pass 1: process rows
        var off = 0
        for (row in 0 until 8) {
            val d0 = data[off]; val d1 = data[off + 1]; val d2 = data[off + 2]; val d3 = data[off + 3]
            val d4 = data[off + 4]; val d5 = data[off + 5]; val d6 = data[off + 6]; val d7 = data[off + 7]

            val tmp0 = d0 + d7; val tmp7 = d0 - d7
            val tmp1 = d1 + d6; val tmp6 = d1 - d6
            val tmp2 = d2 + d5; val tmp5 = d2 - d5
            val tmp3 = d3 + d4; val tmp4 = d3 - d4

            val tmp10 = tmp0 + tmp3; val tmp13 = tmp0 - tmp3
            val tmp11 = tmp1 + tmp2; val tmp12 = tmp1 - tmp2

            data[off] = tmp10 + tmp11
            data[off + 4] = tmp10 - tmp11

            val z1 = (tmp12 + tmp13) * 0.70710678f
            data[off + 2] = tmp13 + z1
            data[off + 6] = tmp13 - z1

            val t10 = tmp4 + tmp5
            val t11 = tmp5 + tmp6
            val t12 = tmp6 + tmp7

            val z5 = (t10 - t12) * 0.38268343f
            val z2 = 0.54119610f * t10 + z5
            val z4 = 1.30656296f * t12 + z5
            val z3 = t11 * 0.70710678f

            val z11 = tmp7 + z3
            val z13 = tmp7 - z3

            data[off + 5] = z13 + z2
            data[off + 3] = z13 - z2
            data[off + 1] = z11 + z4
            data[off + 7] = z11 - z4
            off += 8
        }

        // Pass 2: process columns
        for (col in 0 until 8) {
            val d0 = data[col]; val d1 = data[col + 8]; val d2 = data[col + 16]; val d3 = data[col + 24]
            val d4 = data[col + 32]; val d5 = data[col + 40]; val d6 = data[col + 48]; val d7 = data[col + 56]

            val tmp0 = d0 + d7; val tmp7 = d0 - d7
            val tmp1 = d1 + d6; val tmp6 = d1 - d6
            val tmp2 = d2 + d5; val tmp5 = d2 - d5
            val tmp3 = d3 + d4; val tmp4 = d3 - d4

            val tmp10 = tmp0 + tmp3; val tmp13 = tmp0 - tmp3
            val tmp11 = tmp1 + tmp2; val tmp12 = tmp1 - tmp2

            data[col] = tmp10 + tmp11
            data[col + 32] = tmp10 - tmp11

            val z1 = (tmp12 + tmp13) * 0.70710678f
            data[col + 16] = tmp13 + z1
            data[col + 48] = tmp13 - z1

            val t10 = tmp4 + tmp5
            val t11 = tmp5 + tmp6
            val t12 = tmp6 + tmp7

            val z5 = (t10 - t12) * 0.38268343f
            val z2 = 0.54119610f * t10 + z5
            val z4 = 1.30656296f * t12 + z5
            val z3 = t11 * 0.70710678f

            val z11 = tmp7 + z3
            val z13 = tmp7 - z3

            data[col + 40] = z13 + z2
            data[col + 24] = z13 - z2
            data[col + 8] = z11 + z4
            data[col + 56] = z11 - z4
        }

        // Quantize into zigzag order
        val qBlk = s.qBlock
        for (zz in 0 until 64) {
            val nat = ZIGZAG[zz]
            qBlk[zz] = (data[nat] * invQuant[nat]).roundToInt()
        }

        // Encode DC coefficient (Annex-K DC categories 0..11 -> diff in -2047..2047)
        val dc = qBlk[0]
        val diff = (dc - prevDc).coerceIn(-2047, 2047)
        val effectiveDc = prevDc + diff
        if (diff == 0) {
            s.writeBits(dcHuff.code[0], dcHuff.size[0])
        } else {
            val cat = categoryOf(diff).coerceAtMost(11)
            s.writeBits(dcHuff.code[cat], dcHuff.size[cat])
            val bits = if (diff > 0) diff else diff + (1 shl cat) - 1
            s.writeBits(bits, cat)
        }

        // Encode AC coefficients (1..63, Annex-K AC categories 1..10 -> ac in -1023..1023)
        var lastNonZero = 63
        while (lastNonZero > 0 && qBlk[lastNonZero] == 0) {
            lastNonZero--
        }
        if (lastNonZero == 0) {
            // EOB (0x00)
            s.writeBits(acHuff.code[0x00], acHuff.size[0x00])
            return effectiveDc
        }

        var zeroRun = 0
        for (i in 1..lastNonZero) {
            val ac = qBlk[i].coerceIn(-1023, 1023)
            if (ac == 0) {
                zeroRun++
            } else {
                while (zeroRun >= 16) {
                    // ZRL (0xF0)
                    s.writeBits(acHuff.code[0xF0], acHuff.size[0xF0])
                    zeroRun -= 16
                }
                val cat = categoryOf(ac).coerceAtMost(10)
                val sym = (zeroRun shl 4) or cat
                s.writeBits(acHuff.code[sym], acHuff.size[sym])
                val bits = if (ac > 0) ac else ac + (1 shl cat) - 1
                s.writeBits(bits, cat)
                zeroRun = 0
            }
        }
        if (lastNonZero < 63) {
            s.writeBits(acHuff.code[0x00], acHuff.size[0x00])
        }
        return effectiveDc
    }

    private fun categoryOf(v: Int): Int {
        var a = abs(v)
        var n = 0
        while (a > 0) {
            a = a ushr 1
            n++
        }
        return n.coerceAtMost(11)
    }
}
