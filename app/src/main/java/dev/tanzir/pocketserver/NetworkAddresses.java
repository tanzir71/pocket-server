package dev.tanzir.pocketserver;

import androidx.annotation.Nullable;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Locale;

public final class NetworkAddresses {
    private NetworkAddresses() {}

    @Nullable
    public static String findLanAddress() {
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isUp() || network.isLoopback() || isTailscaleInterface(network)) continue;
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    @Nullable
    public static String findTailscaleAddress() {
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isUp() || network.isLoopback()) continue;
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    if (isTailscaleAddress(address)) return address.getHostAddress().split("%")[0];
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static String httpUrl(String address, int port) {
        if (address == null || address.isBlank()) return "";
        String host = address.contains(":") ? "[" + address + "]" : address;
        return "http://" + host + ":" + port + "/";
    }

    public static boolean isTailscaleAddress(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (address instanceof Inet4Address && bytes.length == 4) {
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            return first == 100 && second >= 64 && second <= 127;
        }
        if (address instanceof Inet6Address && bytes.length == 16) {
            return (bytes[0] & 0xff) == 0xfd
                    && (bytes[1] & 0xff) == 0x7a
                    && (bytes[2] & 0xff) == 0x11
                    && (bytes[3] & 0xff) == 0x5c
                    && (bytes[4] & 0xff) == 0xa1
                    && (bytes[5] & 0xff) == 0xe0;
        }
        return false;
    }

    private static boolean isTailscaleInterface(NetworkInterface network) {
        String name = network.getName().toLowerCase(Locale.ROOT);
        return name.contains("tailscale") || name.equals("tun0");
    }
}
