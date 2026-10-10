package com.hoyin1600p.cma.edition.screens;

import com.google.common.net.HostAndPort;
import com.google.common.net.InetAddresses;
import java.net.InetAddress;

/** Admission validation uses literals only and never resolves a hostname. */
public record PrivateServerAddress(String host, int port) {
    public static PrivateServerAddress parse(String address) {
        if (address == null || address.isBlank()) throw new IllegalArgumentException("Server address is required");
        HostAndPort parsed = HostAndPort.fromString(address.trim()).withDefaultPort(25565);
        String host = parsed.getHost();
        if (!host.equalsIgnoreCase("localhost") && !privateLiteral(host)) {
            throw new IllegalArgumentException("Direct connections are limited to localhost and loopback or private-network IP literals");
        }
        return new PrivateServerAddress(host, parsed.getPort());
    }

    private static boolean privateLiteral(String host) {
        if (!InetAddresses.isInetAddress(host)) return false;
        InetAddress literal = InetAddresses.forString(host);
        return literal.isLoopbackAddress() || literal.isSiteLocalAddress();
    }
}
