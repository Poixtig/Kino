// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.util.SparseArray
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.text.SubtitleDecoderFactory
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.SimpleSubtitleDecoder
import androidx.media3.extractor.text.Subtitle
import androidx.media3.extractor.text.SubtitleDecoder
import androidx.media3.extractor.text.SubtitleParser
import java.util.Arrays
import java.util.zip.Inflater

/**
 * Multi-object Blu-ray HDMV PGS [SubtitleParser] fixing `androidx/media#2534`.
 *
 * Stock Media3 `PgsParser` keeps only a single bitmap buffer and overwrites earlier objects when
 * a Display Set's Presentation Composition Segment (PCS, 0x16) references 2+ simultaneous objects
 * (e.g. top sign translation + bottom dialogue, or bilingual split lines).
 *
 * This parser retains per-epoch palettes (PDS, 0x14), per-object RLE bitmaps (ODS, 0x15,
 * including multi-segment continuations), and every composition object in the PCS (0x16),
 * emitting all visible [Cue]s together on END (0x80).
 */
internal class KinoMultiObjectPgsParser : SubtitleParser {

    private val buffer = ParsableByteArray()
    private val inflatedBuffer = ParsableByteArray()
    private var inflater: Inflater? = null

    private val palettes = SparseArray<IntArray>()
    private val objects = SparseArray<OdsObject>()
    private val pendingObjects = ArrayList<PcsObject>(4)

    private var planeWidth = 0
    private var planeHeight = 0
    private var activePaletteId = 0

    override fun getCueReplacementBehavior(): Int = Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE

    override fun reset() {
        palettes.clear()
        objects.clear()
        pendingObjects.clear()
        planeWidth = 0
        planeHeight = 0
        activePaletteId = 0
    }

    override fun parse(
        data: ByteArray,
        offset: Int,
        length: Int,
        outputOptions: SubtitleParser.OutputOptions,
        output: Consumer<CuesWithTiming>,
    ) {
        buffer.reset(data, offset + length)
        buffer.position = offset
        val activeBuf = maybeInflateData(buffer)
        val cues = ArrayList<Cue>()
        var emittedEnd = false

        while (activeBuf.bytesLeft() >= 3) {
            val sectionType = activeBuf.readUnsignedByte()
            val sectionLength = activeBuf.readUnsignedShort()
            val nextSectionPos = activeBuf.position + sectionLength
            if (nextSectionPos > activeBuf.limit()) {
                activeBuf.position = activeBuf.limit()
                break
            }
            when (sectionType) {
                SECTION_TYPE_PALETTE -> parsePaletteSection(activeBuf, sectionLength)
                SECTION_TYPE_OBJECT -> parseObjectSection(activeBuf, sectionLength)
                SECTION_TYPE_PRESENTATION -> parsePresentationSection(activeBuf, sectionLength)
                SECTION_TYPE_END -> {
                    emittedEnd = true
                    buildCuesInto(cues)
                }
            }
            activeBuf.position = nextSectionPos
        }

        if (emittedEnd || cues.isNotEmpty()) {
            output.accept(CuesWithTiming(cues, C.TIME_UNSET, C.TIME_UNSET))
        }
    }

    private fun maybeInflateData(input: ParsableByteArray): ParsableByteArray {
        if (input.bytesLeft() > 0 && input.peekUnsignedByte() == 0x78) {
            val inf = inflater ?: Inflater().also { inflater = it }
            if (Util.inflate(input, inflatedBuffer, inf)) {
                return inflatedBuffer
            }
        }
        return input
    }

    private fun parsePaletteSection(buf: ParsableByteArray, sectionLength: Int) {
        if (sectionLength < 2 || (sectionLength - 2) % 5 != 0) return
        val paletteId = buf.readUnsignedByte()
        buf.skipBytes(1) // palette version
        val colors = palettes.get(paletteId) ?: IntArray(256).also { palettes.put(paletteId, it) }
        val entryCount = (sectionLength - 2) / 5
        for (i in 0 until entryCount) {
            val index = buf.readUnsignedByte()
            val y = buf.readUnsignedByte()
            val cr = buf.readUnsignedByte()
            val cb = buf.readUnsignedByte()
            val a = buf.readUnsignedByte()
            val r = (y + 1.40200 * (cr - 128)).toInt().coerceIn(0, 255)
            val g = (y - 0.34414 * (cb - 128) - 0.71414 * (cr - 128)).toInt().coerceIn(0, 255)
            val b = (y + 1.77200 * (cb - 128)).toInt().coerceIn(0, 255)
            colors[index] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    private fun parseObjectSection(buf: ParsableByteArray, sectionLength: Int) {
        if (sectionLength < 4) return
        val objectId = buf.readUnsignedShort()
        buf.skipBytes(1) // version
        val sequenceFlag = buf.readUnsignedByte()
        val isFirst = (sequenceFlag and 0x80) != 0
        var remaining = sectionLength - 4

        if (isFirst) {
            if (remaining < 7) return
            val totalDataLen = buf.readUnsignedInt24()
            val width = buf.readUnsignedShort()
            val height = buf.readUnsignedShort()
            remaining -= 7
            val expectedRleLen = (totalDataLen - 4).coerceIn(0, MAX_RLE_BYTES)
            val obj = OdsObject(width, height, expectedRleLen)
            if (remaining > 0) {
                obj.append(buf, remaining)
            }
            if (objects.size() >= MAX_CACHED_OBJECTS && objects.indexOfKey(objectId) < 0) {
                objects.removeAt(0)
            }
            objects.put(objectId, obj)
        } else {
            val existing = objects.get(objectId) ?: return
            if (remaining > 0) {
                existing.append(buf, remaining)
            }
        }
    }

    private fun parsePresentationSection(buf: ParsableByteArray, sectionLength: Int) {
        if (sectionLength < 11) return
        val w = buf.readUnsignedShort()
        val h = buf.readUnsignedShort()
        if (w > 0 && h > 0) {
            planeWidth = w
            planeHeight = h
        }
        buf.skipBytes(1) // frame rate
        buf.skipBytes(2) // composition number
        val compositionState = buf.readUnsignedByte()
        if (compositionState == COMPOSITION_STATE_EPOCH_START) {
            palettes.clear()
            objects.clear()
        }
        buf.skipBytes(1) // palette update flag
        activePaletteId = buf.readUnsignedByte()
        val objectCount = buf.readUnsignedByte()
        pendingObjects.clear()

        var remaining = sectionLength - 11
        for (i in 0 until objectCount) {
            if (remaining < 8) break
            val objectId = buf.readUnsignedShort()
            buf.skipBytes(1) // window id
            val flags = buf.readUnsignedByte()
            val cropped = (flags and 0x80) != 0
            val x = buf.readUnsignedShort()
            val y = buf.readUnsignedShort()
            remaining -= 8
            var cropX = 0
            var cropY = 0
            var cropW = 0
            var cropH = 0
            if (cropped) {
                if (remaining < 8) break
                cropX = buf.readUnsignedShort()
                cropY = buf.readUnsignedShort()
                cropW = buf.readUnsignedShort()
                cropH = buf.readUnsignedShort()
                remaining -= 8
            }
            pendingObjects.add(PcsObject(objectId, x, y, cropped, cropX, cropY, cropW, cropH))
        }
    }

    private fun buildCuesInto(out: MutableList<Cue>) {
        if (planeWidth <= 0 || planeHeight <= 0 || pendingObjects.isEmpty()) return
        val palette = palettes.get(activePaletteId) ?: return
        for (i in 0 until pendingObjects.size) {
            val pcs = pendingObjects[i]
            val ods = objects.get(pcs.objectId) ?: continue
            val cue = decodeObjectToCue(pcs, ods, palette) ?: continue
            out.add(cue)
        }
    }

    private fun decodeObjectToCue(pcs: PcsObject, ods: OdsObject, palette: IntArray): Cue? {
        val srcW = ods.width
        val srcH = ods.height
        if (srcW <= 0 || srcH <= 0 || srcW > 4096 || srcH > 2160 || ods.length <= 0) return null
        val totalPixels = srcW.toLong() * srcH.toLong()
        if (totalPixels <= 0L || totalPixels > MAX_BITMAP_PIXELS) return null

        val pixels = IntArray(totalPixels.toInt())
        val rle = ods.data
        val limit = ods.length
        var p = 0
        var argbPos = 0

        while (argbPos < pixels.size && p < limit) {
            val b0 = rle[p++].toInt() and 0xFF
            if (b0 != 0) {
                pixels[argbPos++] = palette[b0]
                continue
            }
            if (p >= limit) break
            val b1 = rle[p++].toInt() and 0xFF
            if (b1 == 0) {
                // End of line: advance to next scanline if not already at column 0
                val col = argbPos % srcW
                if (col != 0) {
                    argbPos += srcW - col
                }
                continue
            }
            val isLong = (b1 and 0x40) != 0
            val hasColor = (b1 and 0x80) != 0
            val runLen =
                if (isLong) {
                    if (p >= limit) break
                    ((b1 and 0x3F) shl 8) or (rle[p++].toInt() and 0xFF)
                } else {
                    b1 and 0x3F
                }
            val color =
                if (hasColor) {
                    if (p >= limit) break
                    palette[rle[p++].toInt() and 0xFF]
                } else {
                    palette[0]
                }
            val fillEnd = (argbPos + runLen).coerceAtMost(pixels.size)
            Arrays.fill(pixels, argbPos, fillEnd, color)
            argbPos = fillEnd
        }

        val bitmap: Bitmap
        val drawW: Int
        val drawH: Int
        if (pcs.cropped && pcs.cropW > 0 && pcs.cropH > 0) {
            val cx = pcs.cropX.coerceIn(0, srcW - 1)
            val cy = pcs.cropY.coerceIn(0, srcH - 1)
            val cw = pcs.cropW.coerceAtMost(srcW - cx)
            val ch = pcs.cropH.coerceAtMost(srcH - cy)
            if (cw <= 0 || ch <= 0) return null
            val croppedPixels = IntArray(cw * ch)
            for (row in 0 until ch) {
                System.arraycopy(pixels, (cy + row) * srcW + cx, croppedPixels, row * cw, cw)
            }
            bitmap = Bitmap.createBitmap(croppedPixels, cw, ch, Bitmap.Config.ARGB_8888)
            drawW = cw
            drawH = ch
        } else {
            bitmap = Bitmap.createBitmap(pixels, srcW, srcH, Bitmap.Config.ARGB_8888)
            drawW = srcW
            drawH = srcH
        }

        return Cue.Builder()
            .setBitmap(bitmap)
            .setPosition(pcs.x.toFloat() / planeWidth.toFloat())
            .setPositionAnchor(Cue.ANCHOR_TYPE_START)
            .setLine(pcs.y.toFloat() / planeHeight.toFloat(), Cue.LINE_TYPE_FRACTION)
            .setLineAnchor(Cue.ANCHOR_TYPE_START)
            .setSize(drawW.toFloat() / planeWidth.toFloat())
            .setBitmapHeight(drawH.toFloat() / planeHeight.toFloat())
            .build()
    }

    private class OdsObject(
        val width: Int,
        val height: Int,
        initialCap: Int,
    ) {
        var data: ByteArray = ByteArray(initialCap.coerceAtLeast(256))
        var length: Int = 0

        fun append(src: ParsableByteArray, count: Int) {
            val take = count.coerceAtMost(MAX_RLE_BYTES - length)
            if (take <= 0) return
            if (length + take > data.size) {
                val nextCap = maxOf(length + take, data.size * 2).coerceAtMost(MAX_RLE_BYTES)
                data = Arrays.copyOf(data, nextCap)
            }
            src.readBytes(data, length, take)
            length += take
        }
    }

    private data class PcsObject(
        val objectId: Int,
        val x: Int,
        val y: Int,
        val cropped: Boolean,
        val cropX: Int,
        val cropY: Int,
        val cropW: Int,
        val cropH: Int,
    )

    private class PgsSimpleSubtitleDecoder : SimpleSubtitleDecoder("KinoMultiObjectPgs") {
        private val parser = KinoMultiObjectPgsParser()

        override fun decode(data: ByteArray, length: Int, reset: Boolean): Subtitle {
            if (reset) parser.reset()
            return parser.parseToLegacySubtitle(data, 0, length)
        }
    }

    companion object {
        private const val SECTION_TYPE_PALETTE = 0x14
        private const val SECTION_TYPE_OBJECT = 0x15
        private const val SECTION_TYPE_PRESENTATION = 0x16
        private const val SECTION_TYPE_END = 0x80
        private const val COMPOSITION_STATE_EPOCH_START = 0x80

        private const val MAX_CACHED_OBJECTS = 64
        private const val MAX_RLE_BYTES = 2 * 1024 * 1024
        private const val MAX_BITMAP_PIXELS = 4096L * 2160L

        @JvmStatic
        fun wrapParserFactory(delegate: SubtitleParser.Factory): SubtitleParser.Factory =
            object : SubtitleParser.Factory {
                override fun supportsFormat(format: Format): Boolean =
                    MimeTypes.APPLICATION_PGS == format.sampleMimeType || delegate.supportsFormat(format)

                override fun getCueReplacementBehavior(format: Format): Int =
                    if (MimeTypes.APPLICATION_PGS == format.sampleMimeType) {
                        Format.CUE_REPLACEMENT_BEHAVIOR_REPLACE
                    } else {
                        delegate.getCueReplacementBehavior(format)
                    }

                override fun create(format: Format): SubtitleParser =
                    if (MimeTypes.APPLICATION_PGS == format.sampleMimeType) {
                        KinoMultiObjectPgsParser()
                    } else {
                        delegate.create(format)
                    }
            }

        @JvmStatic
        fun createDecoderFactory(): SubtitleDecoderFactory =
            object : SubtitleDecoderFactory {
                override fun supportsFormat(format: Format): Boolean =
                    MimeTypes.APPLICATION_PGS == format.sampleMimeType ||
                        SubtitleDecoderFactory.DEFAULT.supportsFormat(format)

                override fun createDecoder(format: Format): SubtitleDecoder =
                    if (MimeTypes.APPLICATION_PGS == format.sampleMimeType) {
                        PgsSimpleSubtitleDecoder()
                    } else {
                        SubtitleDecoderFactory.DEFAULT.createDecoder(format)
                    }
            }
    }
}
