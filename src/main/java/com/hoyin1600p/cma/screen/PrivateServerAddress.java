package com.hoyin1600p.cma.screen;

import com.google.common.net.HostAndPort;
import com.google.common.net.InetAddresses;

import java.net.InetAddress;

public record PrivateServerAddress(String host, int port) {
    private static final int DEFAULT_PORT = 25565;

    public static PrivateServerAddress parse(String address) {
        if (address == null || address.isBlank()) {
            throw new IllegalArgumentException("Server address is required");
        }
        HostAndPort hostAndPort;
        try {
            hostAndPort = HostAndPort.fromString(address.trim()).withDefaultPort(DEFAULT_PORT);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Server address is not a valid host and port: " + address, exception);
        }
        int port = hostAndPort.getPort();
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Server port must be between 1 and 65535: " + address);
        }
        String host = hostAndPort.getHost();
        if (!host.equalsIgnoreCase("localhost") && !isLoopbackOrPrivateLiteral(host)) {
            throw new IllegalArgumentException("Direct connections are limited to localhost and loopback or private-network IP literals: " + address);
        }
        return new PrivateServerAddress(host, port);
    }

    private static boolean isLoopbackOrPrivateLiteral(String host) {
        if (!InetAddresses.isInetAddress(host)) {
            return false;
        }
        InetAddress literal = InetAddresses.forString(host);
        byte[] addr = literal.getAddress();
        if (addr.length == 4) {
            return isLoopbackOrRfc1918Ipv4(addr, 0);
        }
        if (addr.length == 16) {
            if (isIpv4MappedIpv6(addr)) {
                return isLoopbackOrRfc1918Ipv4(addr, 12);
            }
            if (literal.isLoopbackAddress()) {
                return true;
            }
            // RFC 4193 IPv6 Unique Local Address (fc00::/7); rejects link-local (fe80::/10) and deprecated site-local (fec0::/10).
            return (addr[0] & 0xFE) == 0xFC;
        }
        return false;
    }

    private static boolean isLoopbackOrRfc1918Ipv4(byte[] addr, int offset) {
        int b0 = addr[offset] & 0xFF;
        int b1 = addr[offset + 1] & 0xFF;
        return b0 == 127
                || b0 == 10
                || (b0 == 172 && (b1 & 0xF0) == 16)
                || (b0 == 192 && b1 == 168);
    }

    private static boolean isIpv4MappedIpv6(byte[] addr) {
        for (int i = 0; i < 10; i++) {
            if (addr[i] != 0) {
                return false;
            }
        }
        return (addr[10] & 0xFF) == 0xFF && (addr[11] & 0xFF) == 0xFF;
    }
}
