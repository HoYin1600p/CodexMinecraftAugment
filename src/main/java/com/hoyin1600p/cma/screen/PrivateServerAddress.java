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
        String host = hostAndPort.getHost();
        if (!host.equalsIgnoreCase("localhost") && !isLoopbackOrPrivateLiteral(host)) {
            throw new IllegalArgumentException("Direct connections are limited to localhost and loopback or private-network IP literals: " + address);
        }
        return new PrivateServerAddress(host, hostAndPort.getPort());
    }

    private static boolean isLoopbackOrPrivateLiteral(String host) {
        if (!InetAddresses.isInetAddress(host)) {
            return false;
        }
        InetAddress literal = InetAddresses.forString(host);
        return literal.isLoopbackAddress() || literal.isSiteLocalAddress();
    }
}
