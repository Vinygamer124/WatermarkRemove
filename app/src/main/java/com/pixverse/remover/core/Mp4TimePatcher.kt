package com.pixverse.remover.core

import java.io.RandomAccessFile

/** Doc/ghi creation_time + modification_time (mvhd/tkhd/mdhd) de file xuat giu thoi gian goc. */
object Mp4TimePatcher {
    class Times(val creation: Long, val modification: Long)

    private val CONTAINERS = setOf("moov", "trak", "mdia")

    fun read(raf: RandomAccessFile): Times? {
        var found: Times? = null
        walk(raf, 0L, raf.length()) { type, _, dataPos, _ ->
            if (type == "mvhd" && found == null) found = readTimes(raf, dataPos)
        }
        return found
    }

    fun write(raf: RandomAccessFile, t: Times) {
        walk(raf, 0L, raf.length()) { type, _, dataPos, _ ->
            if (type == "mvhd" || type == "tkhd" || type == "mdhd") writeTimes(raf, dataPos, t)
        }
    }

    private fun readTimes(raf: RandomAccessFile, pos: Long): Times {
        raf.seek(pos)
        val ver = raf.readUnsignedByte()
        raf.skipBytes(3)
        return if (ver == 1) Times(raf.readLong(), raf.readLong())
        else Times(raf.readInt().toLong() and 0xFFFFFFFFL, raf.readInt().toLong() and 0xFFFFFFFFL)
    }

    private fun writeTimes(raf: RandomAccessFile, pos: Long, t: Times) {
        raf.seek(pos)
        val ver = raf.readUnsignedByte()
        raf.skipBytes(3)
        if (ver == 1) { raf.writeLong(t.creation); raf.writeLong(t.modification) }
        else { raf.writeInt(t.creation.toInt()); raf.writeInt(t.modification.toInt()) }
    }

    /** cb(type, boxStart, dataStart(sau header), boxEnd) */
    private fun walk(raf: RandomAccessFile, start: Long, end: Long, cb: (String, Long, Long, Long) -> Unit) {
        var pos = start
        while (pos + 8 <= end) {
            raf.seek(pos)
            var size = raf.readInt().toLong() and 0xFFFFFFFFL
            val tb = ByteArray(4); raf.readFully(tb)
            val type = String(tb, Charsets.ISO_8859_1)
            var header = 8L
            if (size == 1L) { size = raf.readLong(); header = 16L }
            else if (size == 0L) size = end - pos
            if (size < header || pos + size > end) return
            val data = pos + header
            cb(type, pos, data, pos + size)
            if (type in CONTAINERS) walk(raf, data, pos + size, cb)
            pos += size
        }
    }
}
