package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.R
import com.example.ui.theme.AegisGold
import com.example.ui.theme.AegisGoldBright
import com.example.ui.theme.ForgedSlate
import com.example.ui.theme.IvoryPrimary
import com.example.ui.theme.MistSecondary
import com.example.ui.theme.ObsidianOnGold
import kotlin.math.abs

data class QrMatrix(
    val size: Int,
    val modules: BooleanArray
) {
    fun isDark(row: Int, col: Int): Boolean = modules[row * size + col]
}

/**
 * Pure Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, Error Correction Level M, Versions 1..10).
 * Supports up to 213 UTF-8 bytes with zero external dependencies and zero network access.
 */
object QrCodeEncoder {
    const val QUIET_ZONE_MODULES = 4

    // Version -> (dataCodewords, ecCodewordsPerBlock, numBlocksGroup1, dataPerBlockG1, numBlocksGroup2, dataPerBlockG2)
    // Error Correction Level M (15% recovery), ISO/IEC 18004 Table 9.
    private data class VersionSpec(
        val version: Int,
        val totalDataCodewords: Int,
        val ecPerBlock: Int,
        val g1Blocks: Int,
        val g1Data: Int,
        val g2Blocks: Int = 0,
        val g2Data: Int = 0
    )

    private val SPECS = listOf(
        VersionSpec(1, 16, 10, 1, 16),
        VersionSpec(2, 28, 16, 1, 28),
        VersionSpec(3, 44, 26, 1, 44),
        VersionSpec(4, 64, 18, 2, 32),
        VersionSpec(5, 86, 24, 2, 43),
        VersionSpec(6, 108, 16, 4, 27),
        VersionSpec(7, 124, 18, 4, 31),
        VersionSpec(8, 154, 22, 2, 38, 2, 39),
        VersionSpec(9, 182, 22, 3, 36, 2, 37),
        VersionSpec(10, 216, 26, 4, 43, 1, 44)
    )

    private val ALIGNMENT_CENTERS = arrayOf(
        intArrayOf(),
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26),
        intArrayOf(6, 30),
        intArrayOf(6, 34),
        intArrayOf(6, 22, 38),
        intArrayOf(6, 24, 42),
        intArrayOf(6, 26, 46),
        intArrayOf(6, 28, 50)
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

    fun encode(text: String): QrMatrix? {
        val dataBytes = text.toByteArray(Charsets.UTF_8)
        if (dataBytes.isEmpty()) return null
        val spec = SPECS.firstOrNull { spec ->
            val charCountBits = if (spec.version <= 9) 8 else 16
            val neededBits = 4 + charCountBits + dataBytes.size * 8
            neededBits <= spec.totalDataCodewords * 8
        } ?: return null

        val codewords = buildCodewords(dataBytes, spec)
        val size = spec.version * 4 + 17

        var bestMatrix: BooleanArray? = null
        var bestPenalty = Int.MAX_VALUE
        for (mask in 0..7) {
            val candidate = renderMatrix(size, spec.version, codewords, mask)
            val penalty = computePenalty(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMatrix = candidate
            }
        }
        return bestMatrix?.let { QrMatrix(size, it) }
    }

    private fun buildCodewords(dataBytes: ByteArray, spec: VersionSpec): ByteArray {
        val bits = BitBuffer()
        // Byte mode indicator = 0100
        bits.append(0b0100, 4)
        val charCountBits = if (spec.version <= 9) 8 else 16
        bits.append(dataBytes.size, charCountBits)
        for (b in dataBytes) {
            bits.append(b.toInt() and 0xFF, 8)
        }
        val maxBits = spec.totalDataCodewords * 8
        val terminator = minOf(4, maxBits - bits.length)
        bits.append(0, terminator)
        while (bits.length % 8 != 0) bits.append(0, 1)

        var padToggle = true
        while (bits.length < maxBits) {
            bits.append(if (padToggle) 0xEC else 0x11, 8)
            padToggle = !padToggle
        }

        val dataCodewords = bits.toByteArray()
        val dataBlocks = mutableListOf<ByteArray>()
        val ecBlocks = mutableListOf<ByteArray>()
        val genPoly = rsGeneratorPoly(spec.ecPerBlock)

        var offset = 0
        repeat(spec.g1Blocks) {
            val block = dataCodewords.copyOfRange(offset, offset + spec.g1Data)
            offset += spec.g1Data
            dataBlocks += block
            ecBlocks += rsComputeRemainder(block, genPoly, spec.ecPerBlock)
        }
        repeat(spec.g2Blocks) {
            val block = dataCodewords.copyOfRange(offset, offset + spec.g2Data)
            offset += spec.g2Data
            dataBlocks += block
            ecBlocks += rsComputeRemainder(block, genPoly, spec.ecPerBlock)
        }

        val maxDataLen = maxOf(spec.g1Data, spec.g2Data)
        val out = ByteArray(spec.totalDataCodewords + (spec.g1Blocks + spec.g2Blocks) * spec.ecPerBlock)
        var outIdx = 0
        for (i in 0 until maxDataLen) {
            for (block in dataBlocks) {
                if (i < block.size) out[outIdx++] = block[i]
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (ec in ecBlocks) {
                out[outIdx++] = ec[i]
            }
        }
        return out
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val root = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
        }
        return poly
    }

    private fun rsComputeRemainder(data: ByteArray, genPoly: IntArray, ecLen: Int): ByteArray {
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            if (factor != 0) {
                for (i in 0 until ecLen) {
                    rem[i] = rem[i] xor gfMul(genPoly[i + 1], factor)
                }
            }
        }
        return ByteArray(ecLen) { rem[it].toByte() }
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    private fun renderMatrix(size: Int, version: Int, codewords: ByteArray, mask: Int): BooleanArray {
        val dark = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        fun setFunc(r: Int, c: Int, value: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                dark[r * size + c] = value
                isFunction[r * size + c] = true
            }
        }

        // Finder patterns + separators
        fun placeFinder(top: Int, left: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val r = top + dr
                    val c = left + dc
                    if (r !in 0 until size || c !in 0 until size) continue
                    val onBorder = dr in 0..6 && dc in 0..6 &&
                        (dr == 0 || dr == 6 || dc == 0 || dc == 6)
                    val inCenter = dr in 2..4 && dc in 2..4
                    setFunc(r, c, onBorder || inCenter)
                }
            }
        }
        placeFinder(0, 0)
        placeFinder(0, size - 7)
        placeFinder(size - 7, 0)

        // Timing patterns
        for (i in 8 until size - 8) {
            setFunc(6, i, i % 2 == 0)
            setFunc(i, 6, i % 2 == 0)
        }

        // Alignment patterns
        val centers = ALIGNMENT_CENTERS[version]
        for (cy in centers) {
            for (cx in centers) {
                // Skip only the three corners covered by finder patterns. Centres on the timing row or
                // column (version 7+, e.g. (6, 22)) are still drawn; the patterns agree where they overlap.
                val first = centers.first()
                val last = centers.last()
                if ((cy == first && cx == first) || (cy == first && cx == last) || (cy == last && cx == first)) continue
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        val v = maxOf(abs(dr), abs(dc)) != 1
                        setFunc(cy + dr, cx + dc, v)
                    }
                }
            }
        }

        // Reserve format info areas & dark module
        for (i in 0..8) {
            if (!isFunction[8 * size + i]) setFunc(8, i, false)
            if (!isFunction[i * size + 8]) setFunc(i, 8, false)
        }
        for (i in 0..7) {
            setFunc(8, size - 1 - i, false)
            setFunc(size - 1 - i, 8, false)
        }
        setFunc(size - 8, 8, true) // Mandatory dark module

        // Version information for version >= 7
        if (version >= 7) {
            val vBits = computeVersionBits(version)
            for (i in 0 until 18) {
                val bit = ((vBits ushr i) and 1) != 0
                val a = size - 11 + (i % 3)
                val b = i / 3
                setFunc(a, b, bit)
                setFunc(b, a, bit)
            }
        }

        // Place data bits in zigzag columns
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var col = size - 1
        var upward = true
        while (col > 0) {
            if (col == 6) col--
            for (step in 0 until size) {
                val row = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val c = col - dx
                    if (isFunction[row * size + c]) continue
                    var bit = false
                    if (bitIdx < totalBits) {
                        val b = codewords[bitIdx ushr 3].toInt() and 0xFF
                        bit = ((b ushr (7 - (bitIdx and 7))) and 1) != 0
                        bitIdx++
                    }
                    if (applyMask(mask, row, c)) bit = !bit
                    dark[row * size + c] = bit
                }
            }
            upward = !upward
            col -= 2
        }

        // Write format information (EC level M = 0b00)
        val formatBits = computeFormatBits(ecLevelBits = 0b00, mask = mask)
        for (i in 0..5) setFunc(8, i, ((formatBits ushr (14 - i)) and 1) != 0)
        setFunc(8, 7, ((formatBits ushr 8) and 1) != 0)
        setFunc(8, 8, ((formatBits ushr 7) and 1) != 0)
        setFunc(7, 8, ((formatBits ushr 6) and 1) != 0)
        for (i in 9..14) setFunc(14 - i, 8, ((formatBits ushr (14 - i)) and 1) != 0)

        // Second copy (ISO/IEC 18004 7.9.1): bits 14..8 run up column 8 from the bottom (rows size-1..size-7),
        // bits 7..0 run along row 8 (cols size-8..size-1). (size-8, 8) is the dark module, not a format bit.
        for (i in 0..6) setFunc(size - 1 - i, 8, ((formatBits ushr (14 - i)) and 1) != 0)
        setFunc(size - 8, 8, true)
        for (i in 7..14) setFunc(8, size - 15 + i, ((formatBits ushr (14 - i)) and 1) != 0)

        return dark
    }

    private fun applyMask(mask: Int, r: Int, c: Int): Boolean = when (mask) {
        0 -> (r + c) % 2 == 0
        1 -> r % 2 == 0
        2 -> c % 3 == 0
        3 -> (r + c) % 3 == 0
        4 -> ((r / 2) + (c / 3)) % 2 == 0
        5 -> ((r * c) % 2) + ((r * c) % 3) == 0
        6 -> (((r * c) % 2) + ((r * c) % 3)) % 2 == 0
        else -> (((r + c) % 2) + ((r * c) % 3)) % 2 == 0
    }

    private fun computeFormatBits(ecLevelBits: Int, mask: Int): Int {
        val data = (ecLevelBits shl 3) or mask
        var rem = data shl 10
        for (i in 4 downTo 0) {
            if (((rem ushr (i + 10)) and 1) != 0) {
                rem = rem xor (0x537 shl i)
            }
        }
        return ((data shl 10) or rem) xor 0x5412
    }

    private fun computeVersionBits(version: Int): Int {
        var rem = version shl 12
        for (i in 5 downTo 0) {
            if (((rem ushr (i + 12)) and 1) != 0) {
                rem = rem xor (0x1F25 shl i)
            }
        }
        return (version shl 12) or rem
    }

    private fun computePenalty(size: Int, dark: BooleanArray): Int {
        var penalty = 0
        // Rule 1: adjacent same-color modules in rows and columns
        for (r in 0 until size) {
            var runColor = dark[r * size]
            var runLen = 1
            for (c in 1 until size) {
                val color = dark[r * size + c]
                if (color == runColor) {
                    runLen++
                    if (runLen == 5) penalty += 3 else if (runLen > 5) penalty += 1
                } else {
                    runColor = color
                    runLen = 1
                }
            }
        }
        for (c in 0 until size) {
            var runColor = dark[c]
            var runLen = 1
            for (r in 1 until size) {
                val color = dark[r * size + c]
                if (color == runColor) {
                    runLen++
                    if (runLen == 5) penalty += 3 else if (runLen > 5) penalty += 1
                } else {
                    runColor = color
                    runLen = 1
                }
            }
        }
        // Rule 2: 2x2 blocks
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val v = dark[r * size + c]
                if (v == dark[r * size + c + 1] &&
                    v == dark[(r + 1) * size + c] &&
                    v == dark[(r + 1) * size + c + 1]
                ) {
                    penalty += 3
                }
            }
        }
        // Rule 3: finder-like runs (dark:light:dark×3:light:dark) with four light modules on either side.
        // Without this a mask can imitate a finder pattern and scanners fail to locate the code.
        // As in ZXing's MaskUtil, a light run that would extend past the symbol does not count, so the
        // real finder patterns are not scored against every mask.
        fun at(r: Int, c: Int) = dark[r * size + c]
        fun lightRow(r: Int, from: Int, to: Int): Boolean {
            if (from < 0 || to > size) return false
            for (c in from until to) if (at(r, c)) return false
            return true
        }
        fun lightCol(c: Int, from: Int, to: Int): Boolean {
            if (from < 0 || to > size) return false
            for (r in from until to) if (at(r, c)) return false
            return true
        }
        for (r in 0 until size) {
            for (c in 0 until size) {
                if (c + 6 < size && at(r, c) && !at(r, c + 1) && at(r, c + 2) && at(r, c + 3) && at(r, c + 4) &&
                    !at(r, c + 5) && at(r, c + 6) && (lightRow(r, c - 4, c) || lightRow(r, c + 7, c + 11))
                ) {
                    penalty += 40
                }
                if (r + 6 < size && at(r, c) && !at(r + 1, c) && at(r + 2, c) && at(r + 3, c) && at(r + 4, c) &&
                    !at(r + 5, c) && at(r + 6, c) && (lightCol(c, r - 4, r) || lightCol(c, r + 7, r + 11))
                ) {
                    penalty += 40
                }
            }
        }
        // Rule 4: dark ratio balance
        var darkCount = 0
        for (b in dark) if (b) darkCount++
        val total = size * size
        val k = abs(darkCount * 20 - total * 10) / total
        penalty += k * 10
        return penalty
    }

    private class BitBuffer {
        private val bytes = mutableListOf<Int>()
        var length: Int = 0
            private set

        fun append(value: Int, bitCount: Int) {
            for (i in bitCount - 1 downTo 0) {
                val bit = (value ushr i) and 1
                if (length % 8 == 0) bytes += 0
                if (bit == 1) {
                    val idx = length ushr 3
                    bytes[idx] = bytes[idx] or (1 shl (7 - (length and 7)))
                }
                length++
            }
        }

        fun toByteArray(): ByteArray = ByteArray(bytes.size) { bytes[it].toByte() }
    }
}

/**
 * High-contrast scannable QR tile: dark modules on a crisp white background with a 4-module quiet zone.
 */
@Composable
fun JoinQrCodeTile(
    url: String,
    roomCode: String,
    modifier: Modifier = Modifier
) {
    val matrix = remember(url) { QrCodeEncoder.encode(url) }
    val qrDescription = stringResource(R.string.lobby_qr_cd, roomCode)

    if (matrix == null) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = ForgedSlate,
            modifier = modifier
        ) {
            Text(
                text = stringResource(R.string.lobby_qr_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MistSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(16.dp)
            )
        }
        return
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White)
            .aspectRatio(1f)
            .semantics {
                contentDescription = qrDescription
                role = Role.Image
            }
            .testTag("join_qr_canvas")
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val quiet = QrCodeEncoder.QUIET_ZONE_MODULES
            val totalModules = matrix.size + quiet * 2
            val cellSize = minOf(size.width, size.height) / totalModules.toFloat()
            val offsetX = (size.width - cellSize * totalModules) / 2f
            val offsetY = (size.height - cellSize * totalModules) / 2f
            val moduleColor = Color(0xFF0C0E13)

            drawRect(color = Color.White, size = size)
            for (row in 0 until matrix.size) {
                for (col in 0 until matrix.size) {
                    if (matrix.isDark(row, col)) {
                        drawRect(
                            color = moduleColor,
                            topLeft = Offset(
                                x = offsetX + (col + quiet) * cellSize,
                                y = offsetY + (row + quiet) * cellSize
                            ),
                            // Slight overlap avoids hairline anti-aliasing seams on high-DPI screens
                            size = Size(cellSize + 0.5f, cellSize + 0.5f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun JoinQrCodeDialog(
    url: String,
    roomCode: String,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = ForgedSlate,
            border = BorderStroke(1.5.dp, AegisGold.copy(alpha = 0.65f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("join_qr_dialog")
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.lobby_qr_scan_title).uppercase(),
                    style = MaterialTheme.typography.labelLarge,
                    color = AegisGold
                )
                JoinQrCodeTile(
                    url = url,
                    roomCode = roomCode,
                    modifier = Modifier
                        .fillMaxWidth(0.84f)
                        .sizeIn(maxWidth = 260.dp, maxHeight = 260.dp)
                )
                Text(
                    text = roomCode,
                    style = MaterialTheme.typography.displayMedium.copy(letterSpacing = 6.sp),
                    color = AegisGoldBright,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MistSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(2.dp))
                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AegisGold,
                        contentColor = ObsidianOnGold
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("close_qr_dialog_button")
                ) {
                    Text(stringResource(R.string.lobby_qr_close), fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
