package com.auratv.launcher.ui

import android.graphics.Bitmap
import android.graphics.Color
import java.util.BitSet

/**
 * Self-contained pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1..6)
 * with zero third-party dependencies. Supports up to 134 UTF-8 bytes — plenty for LAN Wi-Fi Drop URLs
 * like "http://192.168.1.42:8899/?pin=4821".
 */
object QrCodeEncoder {

    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val totalCodewords: Int,
        val ecCodewordsPerBlock: Int,
        val numBlocks: Int,
        val alignmentCenters: IntArray
    ) {
        val dataCodewords: Int get() = totalCodewords - ecCodewordsPerBlock * numBlocks
    }

    // ECC Level L specifications for QR Versions 1 through 6 (17..134 byte payloads)
    private val SPECS = arrayOf(
        VersionSpec(1, 21, 26, 7, 1, intArrayOf()),
        VersionSpec(2, 25, 44, 10, 1, intArrayOf(6, 18)),
        VersionSpec(3, 29, 70, 15, 1, intArrayOf(6, 22)),
        VersionSpec(4, 33, 100, 20, 1, intArrayOf(6, 26)),
        VersionSpec(5, 37, 134, 26, 1, intArrayOf(6, 30)),
        VersionSpec(6, 41, 172, 18, 2, intArrayOf(6, 34))
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x >= 256) x = x xor 0x11D
        }
        for (i in 255 until 512) {
            GF_EXP[i] = GF_EXP[i - 255]
        }
    }

    fun renderBitmap(
        content: String,
        targetSizePx: Int = 240,
        darkColor: Int = Color.parseColor("#111318"),
        lightColor: Int = Color.parseColor("#F8F6F0")
    ): Bitmap? {
        val matrix = encodeMatrix(content) ?: return null
        val modules = matrix.size
        val quiet = 4
        val totalModules = modules + quiet * 2
        val scale = (targetSizePx / totalModules).coerceAtLeast(2)
        val outSize = totalModules * scale
        val pixels = IntArray(outSize * outSize) { lightColor }
        for (y in 0 until modules) {
            val pyBase = (y + quiet) * scale
            for (x in 0 until modules) {
                if (!matrix[y][x]) continue
                val pxBase = (x + quiet) * scale
                for (dy in 0 until scale) {
                    val rowOffset = (pyBase + dy) * outSize + pxBase
                    for (dx in 0 until scale) {
                        pixels[rowOffset + dx] = darkColor
                    }
                }
            }
        }
        return Bitmap.createBitmap(outSize, outSize, Bitmap.Config.RGB_565).apply {
            setPixels(pixels, 0, outSize, 0, 0, outSize, outSize)
        }
    }

    fun encodeMatrix(content: String): Array<BooleanArray>? {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return null
        val spec = SPECS.firstOrNull { bytes.size <= it.dataCodewords - 2 } ?: return null

        val dataCodewords = buildDataCodewords(bytes, spec.dataCodewords)
        val finalCodewords = interleaveWithEc(dataCodewords, spec)

        val size = spec.size
        val modules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }

        drawFunctionPatterns(modules, isFunction, spec)
        drawCodewords(modules, isFunction, finalCodewords)

        // Evaluate masks 0..7 and pick lowest penalty
        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules: Array<BooleanArray>? = null
        for (mask in 0..7) {
            val candidate = Array(size) { r -> modules[r].clone() }
            applyMask(candidate, isFunction, mask)
            drawFormatBits(candidate, mask)
            val penalty = computePenalty(candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestModules = candidate
            }
        }
        return bestModules ?: modules.also { drawFormatBits(it, bestMask) }
    }

    private fun buildDataCodewords(payload: ByteArray, capacityBytes: Int): IntArray {
        val bits = BitSet()
        var bitLen = 0

        fun appendBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                if (((value ushr i) and 1) != 0) bits.set(bitLen)
                bitLen++
            }
        }

        // Byte mode indicator (0100) + 8-bit length (for Versions 1..9)
        appendBits(0b0100, 4)
        appendBits(payload.size, 8)
        for (b in payload) {
            appendBits(b.toInt() and 0xFF, 8)
        }

        val capacityBits = capacityBytes * 8
        val terminatorLen = minOf(4, capacityBits - bitLen)
        bitLen += terminatorLen
        if (bitLen % 8 != 0) {
            bitLen += 8 - (bitLen % 8)
        }

        val result = IntArray(capacityBytes)
        val writtenBytes = bitLen / 8
        for (i in 0 until writtenBytes) {
            var v = 0
            for (b in 0 until 8) {
                v = (v shl 1) or if (bits.get(i * 8 + b)) 1 else 0
            }
            result[i] = v
        }
        var padIdx = 0
        val padBytes = intArrayOf(0xEC, 0x11)
        for (i in writtenBytes until capacityBytes) {
            result[i] = padBytes[padIdx and 1]
            padIdx++
        }
        return result
    }

    private fun interleaveWithEc(data: IntArray, spec: VersionSpec): IntArray {
        val blockDataLen = spec.dataCodewords / spec.numBlocks
        val dataBlocks = Array(spec.numBlocks) { b ->
            IntArray(blockDataLen) { i -> data[b * blockDataLen + i] }
        }
        val gen = rsGeneratorPoly(spec.ecCodewordsPerBlock)
        val ecBlocks = Array(spec.numBlocks) { b ->
            rsRemainder(dataBlocks[b], gen)
        }
        val out = IntArray(spec.totalCodewords)
        var idx = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until spec.numBlocks) {
                out[idx++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecCodewordsPerBlock) {
            for (b in 0 until spec.numBlocks) {
                out[idx++] = ecBlocks[b][i]
            }
        }
        return out
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val factor = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], factor)
            }
            poly = next
        }
        return poly
    }

    private fun rsRemainder(data: IntArray, gen: IntArray): IntArray {
        val ecLen = gen.size - 1
        val rem = IntArray(ecLen)
        for (d in data) {
            val factor = d xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            if (factor != 0) {
                for (i in 0 until ecLen) {
                    rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
                }
            }
        }
        return rem
    }

    private fun setFunc(modules: Array<BooleanArray>, isFunc: Array<BooleanArray>, x: Int, y: Int, dark: Boolean) {
        if (x in modules.indices && y in modules.indices) {
            modules[y][x] = dark
            isFunc[y][x] = true
        }
    }

    private fun drawFunctionPatterns(
        modules: Array<BooleanArray>,
        isFunc: Array<BooleanArray>,
        spec: VersionSpec
    ) {
        val n = spec.size
        // Timing patterns
        for (i in 0 until n) {
            setFunc(modules, isFunc, 6, i, i % 2 == 0)
            setFunc(modules, isFunc, i, 6, i % 2 == 0)
        }
        // Finder patterns + separators
        drawFinder(modules, isFunc, 3, 3)
        drawFinder(modules, isFunc, n - 4, 3)
        drawFinder(modules, isFunc, 3, n - 4)

        // Alignment patterns
        val centers = spec.alignmentCenters
        for (cy in centers) {
            for (cx in centers) {
                val overlapsFinder = (cx == 6 && cy == 6) ||
                    (cx == 6 && cy == n - 7) ||
                    (cx == n - 7 && cy == 6)
                if (!overlapsFinder) {
                    for (dy in -2..2) {
                        for (dx in -2..2) {
                            val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                            setFunc(modules, isFunc, cx + dx, cy + dy, dist != 1)
                        }
                    }
                }
            }
        }

        // Reserve format info areas + dark module
        for (i in 0..8) {
            if (i != 6) {
                setFunc(modules, isFunc, 8, i, false)
                setFunc(modules, isFunc, i, 8, false)
            }
        }
        for (i in 0 until 8) {
            setFunc(modules, isFunc, n - 1 - i, 8, false)
            setFunc(modules, isFunc, 8, n - 1 - i, false)
        }
        setFunc(modules, isFunc, 8, n - 8, true)
    }

    private fun drawFinder(modules: Array<BooleanArray>, isFunc: Array<BooleanArray>, cx: Int, cy: Int) {
        for (dy in -4..4) {
            for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x in modules.indices && y in modules.indices) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunc(modules, isFunc, x, y, dist != 2 && dist != 4)
                }
            }
        }
    }

    private fun drawCodewords(
        modules: Array<BooleanArray>,
        isFunc: Array<BooleanArray>,
        codewords: IntArray
    ) {
        val n = modules.size
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var right = n - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right--
            for (step in 0 until n) {
                val y = if (upward) n - 1 - step else step
                for (dx in 0..1) {
                    val x = right - dx
                    if (!isFunc[y][x]) {
                        val dark = if (bitIdx < totalBits) {
                            ((codewords[bitIdx ushr 3] ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[y][x] = dark
                        bitIdx++
                    }
                }
            }
            right -= 2
            upward = !upward
        }
    }

    private fun applyMask(modules: Array<BooleanArray>, isFunc: Array<BooleanArray>, mask: Int) {
        val n = modules.size
        for (y in 0 until n) {
            for (x in 0 until n) {
                if (isFunc[y][x]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> (x * y) % 2 + (x * y) % 3 == 0
                    6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                    else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                }
                if (invert) modules[y][x] = !modules[y][x]
            }
        }
    }

    private fun drawFormatBits(modules: Array<BooleanArray>, mask: Int) {
        val n = modules.size
        // ECC Level L format bits = 01
        val data = (0b01 shl 3) or mask
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor (if ((rem ushr 9) != 0) 0x537 else 0)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        for (i in 0..5) modules[8][i] = ((bits ushr (14 - i)) and 1) != 0
        modules[8][7] = ((bits ushr 8) and 1) != 0
        modules[8][8] = ((bits ushr 7) and 1) != 0
        modules[7][8] = ((bits ushr 6) and 1) != 0
        for (i in 9..14) modules[14 - i][8] = ((bits ushr (14 - i)) and 1) != 0

        for (i in 0..6) modules[n - 1 - i][8] = ((bits ushr (14 - i)) and 1) != 0
        for (i in 7..14) modules[8][n - 15 + i] = ((bits ushr (14 - i)) and 1) != 0
    }

    private fun computePenalty(modules: Array<BooleanArray>): Int {
        val n = modules.size
        var penalty = 0
        // Rule 1: adjacent runs of same color
        for (y in 0 until n) {
            var runColor = modules[y][0]
            var runLen = 1
            for (x in 1 until n) {
                if (modules[y][x] == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = modules[y][x]
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (x in 0 until n) {
            var runColor = modules[0][x]
            var runLen = 1
            for (y in 1 until n) {
                if (modules[y][x] == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = modules[y][x]
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        // Rule 2: 2x2 blocks
        for (y in 0 until n - 1) {
            for (x in 0 until n - 1) {
                val c = modules[y][x]
                if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) {
                    penalty += 3
                }
            }
        }
        return penalty
    }
}
