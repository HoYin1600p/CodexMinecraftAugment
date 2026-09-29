package com.hoyin1600p.cma.screen;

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
    }

    @Test
    void rejectsPublicAddressesHostNamesAndMalformedInput() {
        for (String address : new String[]{"8.8.8.8", "172.32.0.1", "vaults.iwolfking.xyz", "localhost.example.com",
                "127.0.0.1.nip.io", "", "127.0.0.1:notaport", "[::1"}) {
            assertThrows(IllegalArgumentException.class, () -> PrivateServerAddress.parse(address), address);
        }
    }
}
