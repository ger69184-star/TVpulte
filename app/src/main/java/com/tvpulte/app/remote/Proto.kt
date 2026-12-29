package com.tvpulte.app.remote

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Минимальный производитель/читатель protobuf wire format для протокола
 * Android TV Remote v2 (Polo pairing + RemoteMessage).
 *
 * Сообщения в соединении идут с varint-префиксом длины (не 4 байта!):
 * сначала varint длины payload, затем сам payload. Это стандарт
 * ProtobufIOStream из google-tv-pairing-protocol.
 *
 * Генерированные protobuf-классы в проект не тянем: протокол маленький,
 * поля с известными номерами кодируются вручную через writeVarintField /
 * writeBytesField, входящие разбираются в плоский список [Field].
 */
object Proto {

    const val WIRE_VARINT = 0
    const val WIRE_FIXED64 = 1
    const val WIRE_LEN = 2
    const val WIRE_FIXED32 = 5

    /** Одно разобранное поле: varint-значение либо байты (строка/вложенное сообщение). */
    data class Field(val number: Int, val wireType: Int, val varint: Long, val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Field) return false
            return number == other.number && wireType == other.wireType &&
                varint == other.varint && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int {
            var r = number * 31 + wireType
            r = r * 31 + varint.hashCode()
            r = r * 31 + bytes.contentHashCode()
            return r
        }
    }

    fun encodeVarint(value: Long): ByteArray {
        val out = ByteArrayOutputStream(10)
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                break
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        return out.toByteArray()
    }

    fun varintField(field: Int, value: Long): ByteArray =
        encodeVarint(((field shl 3) or WIRE_VARINT).toLong()) + encodeVarint(value)

    fun bytesField(field: Int, data: ByteArray): ByteArray =
        encodeVarint(((field shl 3) or WIRE_LEN).toLong()) + encodeVarint(data.size.toLong()) + data

    fun stringField(field: Int, value: String): ByteArray =
        bytesField(field, value.toByteArray(Charsets.UTF_8))

    /** Вложенное сообщение = length-delimited поле. */
    fun messageField(field: Int, payload: ByteArray): ByteArray = bytesField(field, payload)

    /** Фрейм на проводе: varint длины + payload. */
    fun frame(payload: ByteArray): ByteArray = encodeVarint(payload.size.toLong()) + payload

    /** Собрать сообщение из кусков полей (каждый кусок — поле целиком). */
    fun message(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) out.write(p)
        return out.toByteArray()
    }

    /**
     * Прочитать один varint из потока. -1 на чистом EOF, IOException при обрыве
     * на середине varint.
     */
    fun readVarint(input: InputStream): Long {
        var result = 0L
        var shift = 0
        var readAny = false
        while (shift < 64) {
            val b = input.read()
            if (b < 0) {
                if (!readAny) return -1L
                throw IOException("Обрыв потока посреди varint")
            }
            readAny = true
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        throw IOException("Слишком длинный varint")
    }

    /** Прочитать один фрейм (varint-длина + payload). null — чистый EOF. */
    fun readFrame(input: InputStream): ByteArray? {
        val len = readVarint(input)
        if (len < 0) return null
        if (len > 1_048_576) throw IOException("Неправдоподобная длина сообщения: $len")
        val buf = ByteArray(len.toInt())
        var off = 0
        while (off < buf.size) {
            val r = input.read(buf, off, buf.size - off)
            if (r < 0) throw IOException("Обрыв потока посреди сообщения ($off из ${buf.size})")
            off += r
        }
        return buf
    }

    /** Разобрать payload в плоский список полей (без рекурсии в вложенные). */
    fun parse(data: ByteArray): List<Field> {
        val fields = mutableListOf<Field>()
        var pos = 0

        fun readV(): Long {
            var result = 0L
            var shift = 0
            while (pos < data.size && shift < 64) {
                val b = data[pos].toInt() and 0xFF
                pos++
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            throw IOException("Битый varint в сообщении")
        }

        while (pos < data.size) {
            val tag = readV()
            val number = (tag shr 3).toInt()
            val wire = (tag and 0x7).toInt()
            when (wire) {
                WIRE_VARINT -> {
                    val v = readV()
                    fields.add(Field(number, wire, v, ByteArray(0)))
                }
                WIRE_LEN -> {
                    val len = readV().toInt()
                    if (len < 0 || pos + len > data.size) throw IOException("Битое length-поле: $len")
                    val bytes = data.copyOfRange(pos, pos + len)
                    pos += len
                    fields.add(Field(number, wire, 0L, bytes))
                }
                WIRE_FIXED64 -> {
                    if (pos + 8 > data.size) throw IOException("Битое fixed64")
                    pos += 8
                    fields.add(Field(number, wire, 0L, ByteArray(0)))
                }
                WIRE_FIXED32 -> {
                    if (pos + 4 > data.size) throw IOException("Битое fixed32")
                    pos += 4
                    fields.add(Field(number, wire, 0L, ByteArray(0)))
                }
                else -> throw IOException("Неизвестный wire type: $wire")
            }
        }
        return fields
    }

    fun find(fields: List<Field>, number: Int): Field? = fields.firstOrNull { it.number == number }

    fun has(fields: List<Field>, number: Int): Boolean = fields.any { it.number == number }

    fun varintValue(fields: List<Field>, number: Int, default: Long = 0L): Long =
        find(fields, number)?.varint ?: default

    fun bytesValue(fields: List<Field>, number: Int): ByteArray? = find(fields, number)?.bytes

    fun stringValue(fields: List<Field>, number: Int): String? =
        bytesValue(fields, number)?.let { String(it, Charsets.UTF_8) }
}
