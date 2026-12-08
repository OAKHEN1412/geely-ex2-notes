package com.oakhen.perception;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;

/** Client of OAKHEN's LiveTap (see TapProtocol). Blocking, used from the pipeline thread only. */
final class TapClient implements Closeable {
    static final File KEY_FILE = new File("/sdcard/EX2DASH/live.key");
    private Socket s;
    private InputStream in;
    private OutputStream out;
    private byte[] buf = new byte[0];
    String auth;

    void connect(String host, int port) throws IOException {
        s = new Socket();
        s.connect(new InetSocketAddress(host, port), 2000);
        s.setSoTimeout(6000);
        s.setTcpNoDelay(true);
        try { s.setReceiveBufferSize(1 << 20); } catch (Throwable ignored) {}
        in = new BufferedInputStream(s.getInputStream(), 64 * 1024);
        out = s.getOutputStream();
        send(TapProtocol.hello(readKey()));
        String l = readLine();
        TapProtocol.Hello h = TapProtocol.parseHello(l);
        if (!h.ok) throw new IOException("LiveTap refused: " + (h.error == null ? l : h.error));
        auth = h.auth;
    }

    /** header only (cam -1): gear/speed/pdc without touching the camera */
    TapProtocol.Header header(long sinceTs) throws IOException { return next(TapProtocol.CAM_HEADER_ONLY, sinceTs, null); }

    /** request one frame of camera `cam` newer than sinceTs; payload (if any) goes into dst (position 0, limit len) */
    TapProtocol.Header next(int cam, long sinceTs, ByteBuffer dst) throws IOException {
        send(TapProtocol.request(cam, sinceTs));
        TapProtocol.Header h;
        try { h = TapProtocol.parseHeader(readLine()); } catch (IllegalArgumentException e) { throw new IOException(e.getMessage()); }
        if (h.len > 0) {
            if (dst == null) throw new IOException("unexpected payload " + h.len + " bytes on header-only request");
            if (h.len > dst.capacity()) throw new IOException("frame " + h.len + " bytes > buffer " + dst.capacity());
            if (buf.length < h.len) buf = new byte[h.len];
            int o = 0;
            while (o < h.len) {
                int n = in.read(buf, o, h.len - o);
                if (n < 0) throw new EOFException("tap closed mid-frame");
                o += n;
            }
            dst.clear();
            dst.put(buf, 0, h.len);
            dst.flip();
        }
        return h;
    }

    private void send(String line) throws IOException {
        out.write((line + "\n").getBytes("UTF-8"));
        out.flush();
    }

    private String readLine() throws IOException {
        StringBuilder b = new StringBuilder(256);
        for (int c; (c = in.read()) != -1; ) {
            if (c == '\n') return b.toString();
            if (b.length() > 8192) throw new IOException("header too long");
            b.append((char) c);
        }
        throw new EOFException("tap closed");
    }

    static String readKey() {
        try (FileInputStream f = new FileInputStream(KEY_FILE)) {
            byte[] b = new byte[128];
            int n = f.read(b);
            return n > 0 ? new String(b, 0, n, "UTF-8").trim() : "-";
        } catch (Throwable t) { return "-"; }
    }

    @Override public void close() {
        try { if (out != null) { out.write("BYE\n".getBytes("UTF-8")); out.flush(); } } catch (Throwable ignored) {}
        try { if (s != null) s.close(); } catch (Throwable ignored) {}
        s = null; in = null; out = null;
    }
}
