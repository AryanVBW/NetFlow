package com.netflow.predict.engine.owner

import com.netflow.predict.engine.ConnectionOwnerResolver
import org.junit.Assert.assertEquals
import org.junit.Test

class ProcNetTableTest {

    private val tcp = """
          sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
           0: 0100007F:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 11 1 0 100 0 0 10 0
           1: 01ADD70A:9C40 22D8B85D:01BB 01 00000000:00000000 00:00000000 00000000 10123        0 12 1 0 20 4 30 10 -1
    """.trimIndent()

    private val tcp6 = """
          sl  local_address                         remote_address                        st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
           0: 0000000000000000FFFF000001ADD70A:A410 0000000000000000FFFF00000B080808:0050 01 00000000:00000000 00:00000000 00000000 10200        0 13 1
           1: 666E66FD776C6E6600000000010000000:B000 00480626:0000 01 00000000:00000000 00:00000000 00000000 1 0 0 1
           2: 666E66FD0000776C0000000001000000:C350 0028062601002002931848024619C825:01BB 01 00000000:00000000 00:00000000 00000000 10300        0 14 1
    """.trimIndent()

    private val udp = """
          sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode ref pointer drops
         10: 00000000:B26F 00000000:0000 07 00000000:00000000 00:00000000 00000000 10400        0 15 2 0 0
    """.trimIndent()

    private val tun = byteArrayOf(10, 215.toByte(), 173.toByte(), 1)

    @Test
    fun `parses little-endian IPv4 words and finds the exact connection`() {
        val entries = ProcNetTable.parse(tcp)
        assertEquals(2, entries.size)
        val uid = ProcNetTable.findUid(entries, tun, 0x9C40, byteArrayOf(93, 184.toByte(), 216.toByte(), 34), 443)
        assertEquals(10_123, uid)
        assertEquals(
            ConnectionOwnerResolver.UID_UNKNOWN,
            ProcNetTable.findUid(entries, tun, 0x9C41, byteArrayOf(93, 184.toByte(), 216.toByte(), 34), 443),
        )
    }

    @Test
    fun `matches IPv4 connections listed as mapped addresses in tcp6`() {
        val entries = ProcNetTable.parse(tcp6)
        val uid = ProcNetTable.findUid(entries, tun, 0xA410, byteArrayOf(8, 8, 8, 11), 80)
        assertEquals(10_200, uid)
    }

    @Test
    fun `matches native IPv6 connections and skips malformed lines`() {
        val entries = ProcNetTable.parse(tcp6)
        assertEquals(2, entries.size)
        val local = byteArrayOf(0xFD.toByte(), 0x66, 0x6E, 0x66, 0x6C, 0x77, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1)
        val remote = byteArrayOf(0x26, 0x06, 0x28, 0x00, 0x02, 0x20, 0x00, 0x01, 0x02, 0x48, 0x18, 0x93.toByte(), 0x25, 0xC8.toByte(), 0x19, 0x46)
        assertEquals(10_300, ProcNetTable.findUid(entries, local, 0xC350, remote, 443))
    }

    @Test
    fun `falls back to an unconnected UDP socket bound to the port`() {
        val entries = ProcNetTable.parse(udp)
        assertEquals(10_400, ProcNetTable.findUid(entries, tun, 0xB26F, byteArrayOf(1, 1, 1, 1), 53))
    }
}
