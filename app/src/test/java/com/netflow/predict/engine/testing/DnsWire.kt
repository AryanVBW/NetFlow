package com.netflow.predict.engine.testing

import java.io.ByteArrayOutputStream

/** Minimal DNS wire-format writer for tests (no compression unless written by hand). */
internal class DnsWire(id: Int, flags: Int) {
    private val out = ByteArrayOutputStream()
    private var questions = 0
    private var answers = 0
    private var authorities = 0
    private var additionals = 0
    private val header = intArrayOf(id, flags)

    val size: Int get() = 12 + out.size()

    fun question(name: String, type: Int, dnsClass: Int = 1): DnsWire {
        name(name)
        u16(type)
        u16(dnsClass)
        questions++
        return this
    }

    fun answer(name: String, type: Int, ttl: Int, rdata: ByteArray): DnsWire {
        record(name, type, ttl, rdata)
        answers++
        return this
    }

    fun authority(name: String, type: Int, ttl: Int, rdata: ByteArray): DnsWire {
        record(name, type, ttl, rdata)
        authorities++
        return this
    }

    /** Appends raw bytes (e.g. hand-made compressed records) counted as [answerCount] answers. */
    fun raw(bytes: ByteArray, answerCount: Int = 0): DnsWire {
        out.write(bytes)
        answers += answerCount
        return this
    }

    fun build(): ByteArray {
        val body = out.toByteArray()
        val message = ByteArray(12 + body.size)
        put16(message, 0, header[0])
        put16(message, 2, header[1])
        put16(message, 4, questions)
        put16(message, 6, answers)
        put16(message, 8, authorities)
        put16(message, 10, additionals)
        System.arraycopy(body, 0, message, 12, body.size)
        return message
    }

    private fun record(name: String, type: Int, ttl: Int, rdata: ByteArray) {
        name(name)
        u16(type)
        u16(1)
        u16(ttl ushr 16)
        u16(ttl and 0xFFFF)
        u16(rdata.size)
        out.write(rdata)
    }

    private fun name(name: String) = out.write(encodeName(name))

    private fun u16(value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    companion object {
        const val QUERY_FLAGS = 0x0100
        const val RESPONSE_FLAGS = 0x8180

        fun encodeName(name: String): ByteArray {
            val out = ByteArrayOutputStream()
            for (label in name.trimEnd('.').split('.').filter { it.isNotEmpty() }) {
                out.write(label.length)
                out.write(label.toByteArray(Charsets.US_ASCII))
            }
            out.write(0)
            return out.toByteArray()
        }

        fun put16(target: ByteArray, offset: Int, value: Int) {
            target[offset] = (value ushr 8).toByte()
            target[offset + 1] = value.toByte()
        }

        fun query(id: Int, name: String, type: Int): ByteArray = DnsWire(id, QUERY_FLAGS).question(name, type).build()
    }
}
