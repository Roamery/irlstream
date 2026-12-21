package com.irlstream.app.ingest

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Minimal AMF0 reader/writer, enough for RTMP commands and onMetaData. */
object Amf0 {
    object Undefined

    fun decodeAll(data: ByteArray, offset: Int = 0): List<Any?> {
        val buf = ByteBuffer.wrap(data, offset, data.size - offset)
        val out = ArrayList<Any?>()
        while (buf.hasRemaining()) {
            out += try { read(buf) } catch (e: Exception) { break }
        }
        return out
    }

    private fun read(buf: ByteBuffer): Any? = when (val type = buf.get().toInt() and 0xff) {
        0x00 -> buf.double
        0x01 -> buf.get().toInt() != 0
        0x02 -> readString(buf, buf.short.toInt() and 0xffff)
        0x03 -> readObjectBody(buf)
        0x05 -> null
        0x06 -> Undefined
        0x08 -> { buf.int; readObjectBody(buf) } // ECMA array: count is advisory
        0x0a -> List(buf.int) { read(buf) }
        0x0b -> { val t = buf.double; buf.short; t }
        0x0c -> readString(buf, buf.int)
        else -> throw IllegalArgumentException("AMF0 type $type")
    }

    private fun readString(buf: ByteBuffer, len: Int): String {
        val bytes = ByteArray(len)
        buf.get(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun readObjectBody(buf: ByteBuffer): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        while (true) {
            val key = readString(buf, buf.short.toInt() and 0xffff)
            if (key.isEmpty() && (buf.get(buf.position()).toInt() and 0xff) == 0x09) {
                buf.get()
                return map
            }
            map[key] = read(buf)
        }
    }

    fun encode(vararg values: Any?): ByteArray {
        val out = ByteArrayOutputStream()
        values.forEach { write(out, it) }
        return out.toByteArray()
    }

    private fun write(out: ByteArrayOutputStream, v: Any?) {
        when (v) {
            null -> out.write(0x05)
            Undefined -> out.write(0x06)
            is Number -> {
                out.write(0x00)
                out.write(ByteBuffer.allocate(8).putDouble(v.toDouble()).array())
            }
            is Boolean -> { out.write(0x01); out.write(if (v) 1 else 0) }
            is String -> { out.write(0x02); writeKey(out, v) }
            is Map<*, *> -> {
                out.write(0x03)
                v.forEach { (k, value) -> writeKey(out, k.toString()); write(out, value) }
                out.write(0); out.write(0); out.write(0x09)
            }
            else -> throw IllegalArgumentException("Cannot encode $v")
        }
    }

    private fun writeKey(out: ByteArrayOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        out.write(b.size shr 8); out.write(b.size and 0xff)
        out.write(b)
    }
}
