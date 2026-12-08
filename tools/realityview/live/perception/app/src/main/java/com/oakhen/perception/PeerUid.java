package com.oakhen.perception;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;

/**
 * Owner uid of a loopback TCP peer, from /proc/net/tcp{,6} (readable by apps on Android 9). For a connection accepted on
 * our server port, the CLIENT's own socket row is: local port == the client's source port, remote port == our port, state ESTABLISHED (01).
 */
final class PeerUid {
    private PeerUid() {}

    static final int UID_ROOT = 0, UID_SYSTEM = 1000, UID_SHELL = 2000;

    static boolean allowed(int uid) { return uid == UID_ROOT || uid == UID_SYSTEM || uid == UID_SHELL; }

    /** uid of the established row (clientPort -> serverPort) in a /proc/net/tcp-style table, or -1 if absent / unparsable */
    static int parse(Iterable<String> lines, int clientPort, int serverPort) {
        for (String l : lines) {
            String[] f = l == null ? new String[0] : l.trim().split("\s+");
            if (f.length < 8 || !f[3].equals("01")) continue;            // header line / not ESTABLISHED
            if (port(f[1]) == clientPort && port(f[2]) == serverPort) {
                try { return Integer.parseInt(f[7]); } catch (NumberFormatException e) { return -1; }
            }
        }
        return -1;
    }

    private static int port(String addr) {
        int c = addr.lastIndexOf(':');
        if (c < 0) return -1;
        try { return Integer.parseInt(addr.substring(c + 1), 16); } catch (NumberFormatException e) { return -1; }
    }

    /** uid of the peer or -1 (unknown -> caller must reject) */
    static int lookup(int clientPort, int serverPort) {
        for (String file : new String[]{"/proc/net/tcp6", "/proc/net/tcp"}) {
            try (BufferedReader r = new BufferedReader(new FileReader(file), 8192)) {
                java.util.ArrayList<String> rows = new java.util.ArrayList<>();
                for (String l; (l = r.readLine()) != null; ) rows.add(l);
                int u = parse(rows, clientPort, serverPort);
                if (u >= 0) return u;
            } catch (IOException | SecurityException ignored) {}
        }
        return -1;
    }
}
