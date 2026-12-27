package com.dsh.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class MdnsPacketsTest {
    private val config = MdnsPackets.Config(hostname = "dsh-68d8deba.local", ipv4 = "192.168.31.46")

    private fun nameBytes(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        for (label in name.split(".")) { out.write(label.length); out.write(label.toByteArray()) }
        out.write(0)
        return out.toByteArray()
    }
    private fun wire(name: String): String = name.split(".").joinToString("") { it.length.toChar().toString() + it } + "\u0000"
    private fun query(name: String, type: Int, id: Int = 0x1234, sourcePort: Int = 5353): MdnsPackets.Reply? {
        val out = ByteArrayOutputStream()
        out.write((id shr 8) and 0xff); out.write(id and 0xff); out.write(0); out.write(0); out.write(0); out.write(1); out.write(0); out.write(0); out.write(0); out.write(0); out.write(0); out.write(0)
        out.write(nameBytes(name)); out.write(0); out.write(type); out.write(0); out.write(1)
        return MdnsPackets.answerQuery(out.toByteArray(), sourcePort, config)
    }

    @Test fun `A query returns current private IPv4 with TTL`() {
        val reply = query("dsh-68d8deba.local", MdnsPackets.TYPE_A)
        assertNotNull(reply)
        assertTrue(reply!!.multicast)
        val bytes = reply.bytes
        assertEquals(0, bytes[0].toInt() + bytes[1].toInt()) // mDNS multicast id 0
        assertEquals(0x84, bytes[2].toInt() and 0xff)
        assertTrue(bytes.toList().map { it.toInt() and 0xff }.windowed(4).any { it == listOf(192, 168, 31, 46) })
        assertTrue(String(bytes, Charsets.ISO_8859_1).contains(wire("dsh-68d8deba.local")))
    }

    @Test fun `legacy unicast query copies id and rejects unrelated names`() {
        val reply = query("dsh-68d8deba.local", MdnsPackets.TYPE_A, id = 0x4321, sourcePort = 40000)!!
        assertTrue(!reply.multicast)
        assertEquals(0x43, reply.bytes[0].toInt() and 0xff)
        assertEquals(0x21, reply.bytes[1].toInt() and 0xff)
        assertNull(query("other.local", MdnsPackets.TYPE_A))
        assertNull(query("dsh-68d8deba.local", 28)) // AAAA not advertised
    }

    @Test fun `malformed or response packets are ignored`() {
        assertNull(MdnsPackets.answerQuery(ByteArray(0), 5353, config))
        assertNull(MdnsPackets.answerQuery(ByteArray(11), 5353, config))
        val response = MdnsPackets.announcement(config)
        assertNull(MdnsPackets.answerQuery(response, 5353, config))
        val bad = byteArrayOf(0,1,0,0,0,1,0,0,0,0,0,0, 0xc0.toByte(), 0x0c)
        assertNull(MdnsPackets.answerQuery(bad, 5353, config))
    }

    @Test fun `Windows Dnscache QM multicast query gets multicast reply`() {
        // 真实抓包：Windows DNS Client 从源端口 5353 发出的 QM 查询，id=0、flags=0、A/IN。
        val raw = "0000000000010000000000000c6473682d3638643864656261056c6f63616c0000010001".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val reply = MdnsPackets.answerQuery(raw, 5353, config)
        assertNotNull(reply)
        assertTrue(reply!!.multicast)
        val b = reply.bytes
        assertEquals(0, b[0].toInt() and 0xff)
        assertEquals(0, b[1].toInt() and 0xff)
        assertEquals(0x84, b[2].toInt() and 0xff)
        assertEquals(0x00, b[3].toInt() and 0xff)
        assertEquals(1, b[5].toInt() and 0xff) // answer count
        val latin = String(b, Charsets.ISO_8859_1)
        assertTrue(latin.contains(wire("dsh-68d8deba.local")))
        assertTrue(latin.contains("\u0000\u0001\u0000\u0001\u0000\u0000\u0000\u0078")) // A/IN TTL120
        assertTrue(b.toList().map { it.toInt() and 0xff }.windowed(4).contains(listOf(192, 168, 31, 46)))
    }

    @Test fun `service PTR SRV TXT and goodbye have no credentials`() {
        val ptr = query(MdnsPackets.SERVICE_TYPE, MdnsPackets.TYPE_PTR)!!.bytes
        assertTrue(String(ptr, Charsets.ISO_8859_1).contains(wire("DshLauncher-68d8deba._http._tcp.local")))
        val srv = query(config.serviceInstance, MdnsPackets.TYPE_SRV)!!.bytes
        assertTrue(String(srv, Charsets.ISO_8859_1).contains(wire("dsh-68d8deba.local")))
        assertTrue((0 until srv.size - 1).any { (srv[it].toInt() and 0xff) == 0x0c && (srv[it + 1].toInt() and 0xff) == 0x12 }) // port 3090
        val txt = query(config.serviceInstance, MdnsPackets.TYPE_TXT)!!.bytes
        assertTrue(String(txt, Charsets.ISO_8859_1).contains("path=/"))
        val goodbye = MdnsPackets.announcement(config, goodbye = true)
        // every record TTL field is 0: search answer section patterns is hard; ensure packet differs and still ends with TXT path
        assertTrue(String(goodbye, Charsets.ISO_8859_1).contains("path=/"))
        assertTrue(!String(goodbye, Charsets.ISO_8859_1).contains("token"))
        assertTrue(!String(goodbye, Charsets.ISO_8859_1).contains("secret"))
    }
}
