package com.oregonradiocompany.orcpixelstv.net

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.Inflater

object FrameProtocol {
    const val MAGIC_0: Byte = 0x4F // 'O'
    const val MAGIC_1: Byte = 0x50 // 'P'
    const val TYPE_RAW_RGB24: Int = 1
    const val TYPE_ZLIB_RGB24: Int = 2
    const val HEADER_LEN = 7
    const val MIN_DIM = 4
    /**
     * v0.4.0 frame limits (v0.3.0 was 512 per side, 1 MiB per WS message).
     * Any side up to [MAX_DIM], at most [MAX_PIXELS] pixels: 1280x720 (and 640x360, 960x540, ...).
     * Worst case is a raw (type 1) 1280x720 frame: 2,764,807 bytes, under [MAX_WS_PAYLOAD].
     */
    const val MAX_DIM = 1280
    const val MAX_FRAME_W = 1280
    const val MAX_FRAME_H = 720
    const val MAX_PIXELS = MAX_FRAME_W * MAX_FRAME_H
    const val LEGACY_MAX_DIM = 512
    const val MAX_WS_PAYLOAD = 4 * 1024 * 1024

    data class DecodedFrame(val width: Int, val height: Int, val rgb: ByteArray)

    fun checkDims(width: Int, height: Int) {
        require(width in MIN_DIM..MAX_DIM && height in MIN_DIM..MAX_DIM) {
            "Dimensions out of range: ${width}x${height}"
        }
        require(width * height <= MAX_PIXELS) { "Frame has too many pixels: ${width}x${height}" }
    }

    fun decodeOpFrame(data: ByteArray): DecodedFrame = decodeOpFrame(data, data.size, null) { ByteArray(it) }

    /**
     * Decode an OP frame from data[0 until len]. [inflater] may be a reused Inflater (reset here, not ended);
     * [alloc] supplies the RGB output buffer of exactly the requested size (lets the caller recycle buffers).
     */
    fun decodeOpFrame(data: ByteArray, len: Int, inflater: Inflater?, alloc: (Int) -> ByteArray): DecodedFrame {
        require(len >= HEADER_LEN && len <= data.size) { "Frame too short" }
        require(data[0] == MAGIC_0 && data[1] == MAGIC_1) { "Bad magic" }
        val kind = data[2].toInt() and 0xFF
        val width = (data[3].toInt() and 0xFF) or ((data[4].toInt() and 0xFF) shl 8)
        val height = (data[5].toInt() and 0xFF) or ((data[6].toInt() and 0xFF) shl 8)
        checkDims(width, height)
        val expected = width * height * 3
        val rgb = when (kind) {
            TYPE_RAW_RGB24 -> {
                require(len == HEADER_LEN + expected) { "Invalid raw payload size" }
                val out = alloc(expected)
                System.arraycopy(data, HEADER_LEN, out, 0, expected)
                out
            }
            TYPE_ZLIB_RGB24 -> inflateExact(data, HEADER_LEN, len - HEADER_LEN, expected, inflater, alloc)
            else -> throw IllegalArgumentException("Unsupported frame type: $kind")
        }
        return DecodedFrame(width, height, rgb)
    }

    private fun inflateExact(
        src: ByteArray,
        off: Int,
        len: Int,
        expected: Int,
        reuse: Inflater?,
        alloc: (Int) -> ByteArray,
    ): ByteArray {
        val inflater = reuse ?: Inflater()
        if (reuse != null) inflater.reset()
        try {
            inflater.setInput(src, off, len)
            val out = alloc(expected)
            var total = 0
            while (!inflater.finished()) {
                if (total >= expected) {
                    // Check if extra uncompressed bytes exist (zip bomb guard)
                    val probe = ByteArray(1)
                    val extra = inflater.inflate(probe)
                    if (extra > 0) throw IllegalArgumentException("Decompressed payload exceeds $expected bytes")
                    if (inflater.needsInput()) break
                }
                val n = inflater.inflate(out, total, expected - total)
                if (n == 0 && inflater.needsInput()) break
                total += n
            }
            require(total == expected) { "Decompressed size $total != expected $expected" }
            return out
        } finally {
            if (reuse == null) inflater.end()
        }
    }

    fun isPrivateLanAddress(addr: InetAddress?): Boolean {
        if (addr == null) return false
        if (addr.isLoopbackAddress) return true
        val v4 = addr as? Inet4Address ?: return false
        val b = v4.address
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        return b0 == 10 ||
            b0 == 127 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168)
    }

    fun wsAcceptKey(clientKey: String): String {
        val magic = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        val sha1 = MessageDigest.getInstance("SHA-1")
            .digest((clientKey.trim() + magic).toByteArray(Charsets.US_ASCII))
        return Base64.getEncoder().encodeToString(sha1)
    }

    data class WsMessage(val opcode: Int, val payload: ByteArray)

    fun readWsMessage(input: InputStream): WsMessage? {
        val b0 = input.read()
        if (b0 == -1) return null
        val b1 = input.read()
        if (b1 == -1) throw EOFException("Truncated WS header")

        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var len = (b1 and 0x7F).toLong()
        if (len == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi < 0 || lo < 0) throw EOFException("Truncated WS length16")
            len = ((hi shl 8) or lo).toLong()
        } else if (len == 127L) {
            var v = 0L
            for (i in 0 until 8) {
                val b = input.read()
                if (b < 0) throw EOFException("Truncated WS length64")
                v = (v shl 8) or b.toLong()
            }
            len = v
        }
        require(len in 0..MAX_WS_PAYLOAD) { "WS frame too large: $len" }
        val mask = if (masked) readExact(input, 4) else null
        val payload = readExact(input, len.toInt())
        if (mask != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor (mask[i % 4].toInt() and 0xFF)).toByte()
            }
        }
        return WsMessage(opcode, payload)
    }

    fun writeWsFrame(output: OutputStream, opcode: Int, payload: ByteArray) {
        val out = ByteArrayOutputStream(payload.size + 10)
        out.write(0x80 or (opcode and 0x0F))
        when {
            payload.size <= 125 -> out.write(payload.size)
            payload.size <= 65535 -> {
                out.write(126)
                out.write((payload.size ushr 8) and 0xFF)
                out.write(payload.size and 0xFF)
            }
            else -> {
                out.write(127)
                val l = payload.size.toLong()
                for (shift in 56 downTo 0 step 8) {
                    out.write(((l ushr shift) and 0xFF).toInt())
                }
            }
        }
        out.write(payload)
        output.write(out.toByteArray())
        output.flush()
    }

    fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var off = 0
        while (off < count) {
            val n = input.read(buf, off, count - off)
            if (n < 0) throw EOFException("Unexpected EOF after $off/$count bytes")
            off += n
        }
        return buf
    }
}
