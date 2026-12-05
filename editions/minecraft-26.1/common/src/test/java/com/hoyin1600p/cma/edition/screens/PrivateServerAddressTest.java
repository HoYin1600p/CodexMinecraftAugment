package com.hoyin1600p.cma.edition.screens;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PrivateServerAddressTest {
    @Test
    void acceptsLocalhostLoopbackAndPrivateLiterals() {
        assertEquals(new PrivateServerAddress("127.0.0.1", 25590), PrivateServerAddress.parse("127.0.0.1:25590"));
        assertEquals(new PrivateServerAddress("localhost", 25565), PrivateServerAddress.parse("localhost"));
        assertEquals(new PrivateServerAddress("192.168.1.20", 25565), PrivateServerAddress.parse(" 192.168.1.20 "));
        assertEquals(new PrivateServerAddress("10.0.0.5", 25577), PrivateServerAddress.parse("10.0.0.5:25577"));
        assertEquals(new PrivateServerAddress("172.16.4.1", 25565), PrivateServerAddress.parse("172.16.4.1"));
        assertEquals(new PrivateServerAddress("::1", 25565), PrivateServerAddress.parse("[::1]"));
        assertEquals(new PrivateServerAddress("fc00::1", 25565), PrivateServerAddress.parse("[fc00::1]"));
        assertEquals(new PrivateServerAddress("fd12::1", 25565), PrivateServerAddress.parse("[fd12::1]"));
        assertEquals(new PrivateServerAddress("::ffff:192.168.1.5", 25565), PrivateServerAddress.parse("[::ffff:192.168.1.5]"));
    }

    @Test
    void rejectsPublicAddressesHostNamesAndMalformedInput() {
        for (String address : new String[]{"8.8.8.8", "1.1.1.1", "172.32.0.1", "169.254.169.254", "192.0.2.1",
                "[fe80::1]", "[fec0::1]", "[2002::1]", "[::ffff:8.8.8.8]",
                "127.0.0.1:0", "[::1]:0",
                "play.example.com", "localhost.example.com", "127.0.0.1.nip.io", "", "127.0.0.1:notaport", "[::1"}) {
            assertThrows(IllegalArgumentException.class, () -> PrivateServerAddress.parse(address), address);
        }
    }
}
