package com.irlstream.app.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IrcLineTest {
    @Test
    fun aMessageWithTags() {
        val line = IrcLine.parse("@color=#FF0000;display-name=Someone;flag :someone!u@host PRIVMSG #chan :hello : there")!!
        assertEquals(mapOf("color" to "#FF0000", "display-name" to "Someone", "flag" to ""), line.tags)
        assertEquals("someone!u@host", line.prefix)
        assertEquals("PRIVMSG", line.command)
        assertEquals("hello : there", line.trailing)
    }

    @Test
    fun aPingHasNoPrefix() =
        assertEquals(IrcLine(emptyMap(), "", "PING", "tmi.twitch.tv"), IrcLine.parse("PING :tmi.twitch.tv"))

    @Test
    fun aCutOffLineIsNull() {
        assertNull(IrcLine.parse("@a=b"))
        assertNull(IrcLine.parse(":prefix"))
    }

    @Test
    fun tagEscapes() = assertEquals("a b;c", IrcLine.unescape("a\\sb\\:c"))
}
