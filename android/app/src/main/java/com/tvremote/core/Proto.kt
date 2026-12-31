package com.tvremote.core

import java.io.ByteArrayOutputStream

/** Just enough Protocol Buffers for the Android TV Remote v2 protocol. */
object Proto {
    /** Reads a varint at [start]: (value, size), or null when the bytes end first. */
    fun readVarint(bytes: ByteArray, start: Int, end: Int = bytes.size): Pair<Long, Int>? {
        var value = 0L
        var shift = 0
        var i = start
        while (i < end && i - start < 10) {
            val b = bytes[i].toInt() and 0xFF
            value = value or ((b and 0x7F).toLong() shl shift)
            i++
            if (b and 0x80 == 0) return value to (i - start)
            shift += 7
        }
        return null
    }

    fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream(10)
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
        return out.toByteArray()
    }

    fun message(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()
}

class ProtoWriter {
    private val data = ByteArrayOutputStream()

    fun toByteArray(): ByteArray = data.toByteArray()

    private fun tag(field: Int, wire: Int) = data.write(Proto.varint(((field shl 3) or wire).toLong()))

    fun uint(field: Int, value: Long): ProtoWriter {
        tag(field, 0)
        data.write(Proto.varint(value))
        return this
    }

    fun int(field: Int, value: Int) = uint(field, value.toLong())

    fun bool(field: Int, value: Boolean) = uint(field, if (value) 1 else 0)

    fun bytes(field: Int, value: ByteArray): ProtoWriter {
        tag(field, 2)
        data.write(Proto.varint(value.size.toLong()))
        data.write(value)
        return this
    }

    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun message(field: Int, build: ProtoWriter.() -> Unit) = bytes(field, Proto.message(build))
}

/** A decoded message: field number → values (Long for varints and fixed, ByteArray for length-delimited). */
class ProtoMessage private constructor(private val fields: Map<Int, List<Any>>) {

    fun has(field: Int) = fields.containsKey(field)
    fun uint(field: Int): Long? = fields[field]?.firstOrNull { it is Long } as Long?
    fun int(field: Int): Int? = uint(field)?.toInt()
    fun bool(field: Int): Boolean? = uint(field)?.let { it != 0L }
    fun bytes(field: Int): ByteArray? = fields[field]?.firstOrNull { it is ByteArray } as ByteArray?
    fun string(field: Int): String? = bytes(field)?.toString(Charsets.UTF_8)
    fun message(field: Int): ProtoMessage? = bytes(field)?.let { parse(it) }

    companion object {
        fun parse(data: ByteArray): ProtoMessage? {
            val fields = HashMap<Int, MutableList<Any>>()
            var i = 0
            while (i < data.size) {
                val (key, keySize) = Proto.readVarint(data, i) ?: return null
                i += keySize
                val field = (key ushr 3).toInt()
                val value: Any = when ((key and 7).toInt()) {
                    0 -> {
                        val (v, size) = Proto.readVarint(data, i) ?: return null
                        i += size
                        v
                    }
                    1 -> {
                        if (i + 8 > data.size) return null
                        var v = 0L
                        for (k in 7 downTo 0) v = (v shl 8) or (data[i + k].toLong() and 0xFF)
                        i += 8
                        v
                    }
                    2 -> {
                        val (len, size) = Proto.readVarint(data, i) ?: return null
                        i += size
                        val end = i + len.toInt()
                        if (len < 0 || end > data.size) return null
                        val bytes = data.copyOfRange(i, end)
                        i = end
                        bytes
                    }
                    5 -> {
                        if (i + 4 > data.size) return null
                        var v = 0L
                        for (k in 3 downTo 0) v = (v shl 8) or (data[i + k].toLong() and 0xFF)
                        i += 4
                        v
                    }
                    else -> return null
                }
                fields.getOrPut(field) { mutableListOf() }.add(value)
            }
            return ProtoMessage(fields)
        }
    }
}
