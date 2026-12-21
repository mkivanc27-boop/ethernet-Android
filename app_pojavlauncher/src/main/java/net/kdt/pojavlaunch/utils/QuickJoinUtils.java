package net.kdt.pojavlaunch.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Builds the game arguments that make Minecraft connect to a server right after loading,
 * so the player skips the title screen and the server list.
 */
public final class QuickJoinUtils {
    private static final int DEFAULT_PORT = 25565;

    /** Regional address prefixes that servers commonly publish (eu.example.com, de.example.com ...). */
    private static final String[] REGION_PREFIXES = {
            "eu.", "na.", "east.", "west.", "as.", "asia.", "sa.", "au.", "oce.",
            "tr.", "de.", "fr.", "uk.", "nl.", "pl.", "fi.", "ru.", "us.", "ca.", "sg.", "jp.", "br.", "me."
    };

    private QuickJoinUtils() {}

    /**
     * The addresses worth testing to find the closest region of a server: the plain domain, plus the same
     * domain behind each regional prefix. An address that already starts with a prefix is reduced to the
     * plain domain first. IP addresses have no regions, so only the address itself comes back for them.
     * @return the candidates, the plain domain first; empty when the host is empty
     */
    public static List<String> regionCandidates(String host) {
        List<String> hosts = new ArrayList<>();
        if (host == null) return hosts;
        String base = host.trim().toLowerCase(Locale.ROOT);
        if (base.isEmpty()) return hosts;
        for (String prefix : REGION_PREFIXES) {
            // only strip it when a real domain is left ("tr.net" is a domain, not the region "tr" of "net")
            if (base.startsWith(prefix) && base.substring(prefix.length()).indexOf('.') > 0) {
                base = base.substring(prefix.length());
                break;
            }
        }
        hosts.add(base);
        if (base.indexOf('.') > 0 && !isIpLiteral(base)) {
            for (String prefix : REGION_PREFIXES) hosts.add(prefix + base);
        }
        return hosts;
    }

    /** True for IPv4 (digits and dots only) and IPv6 (contains a colon) addresses. */
    static boolean isIpLiteral(String host) {
        if (host.indexOf(':') >= 0) return true;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c != '.' && (c < '0' || c > '9')) return false;
        }
        return true;
    }

    /**
     * @param address "host" or "host:port" (a bracketed IPv6 address is accepted too)
     * @param useQuickPlay true for Minecraft 23w14a / 1.20 and newer, false for older versions
     * @return the arguments, or an empty list when the address is empty or not valid
     */
    public static List<String> buildArgs(String address, boolean useQuickPlay) {
        if (address == null) return Collections.emptyList();
        String trimmed = address.trim();
        if (trimmed.isEmpty() || trimmed.length() > 255) return Collections.emptyList();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || c == '"' || c == '\'' || c == '\\') return Collections.emptyList();
        }

        String host = trimmed;
        int port = DEFAULT_PORT;
        if (trimmed.startsWith("[")) {
            int end = trimmed.indexOf(']');
            if (end < 2) return Collections.emptyList();
            host = trimmed.substring(1, end);
            String rest = trimmed.substring(end + 1);
            if (!rest.isEmpty()) {
                if (!rest.startsWith(":")) return Collections.emptyList();
                port = parsePort(rest.substring(1));
            }
        } else {
            int colon = trimmed.lastIndexOf(':');
            if (colon >= 0) {
                if (trimmed.indexOf(':') != colon) return Collections.emptyList(); // raw IPv6 needs brackets
                host = trimmed.substring(0, colon);
                port = parsePort(trimmed.substring(colon + 1));
            }
        }
        if (host.isEmpty() || port < 0) return Collections.emptyList();

        List<String> args = new ArrayList<>();
        if (useQuickPlay) {
            args.add("--quickPlayMultiplayer");
            args.add((host.indexOf(':') >= 0 ? "[" + host + "]" : host) + ":" + port);
        } else {
            args.add("--server");
            args.add(host);
            args.add("--port");
            args.add(Integer.toString(port));
        }
        return args;
    }

    /**
     * @return {host, port} of the address, or null when it is empty or not valid
     */
    public static String[] parseEndpoint(String address) {
        List<String> args = buildArgs(address, false);
        if (args.size() != 4) return null;
        return new String[]{args.get(1), args.get(3)};
    }

    /** @return the port, or -1 when it is not a number between 1 and 65535 */
    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text);
            return port >= 1 && port <= 65535 ? port : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
