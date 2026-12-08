package com.oakhen.rv;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

final class Fx {
    private Fx() {}

    static Path dir() { return Paths.get(System.getProperty("rv.fixtures", "../fixtures")); }

    static Path need(String name) {
        Path p = dir().resolve(name);
        assumeTrue(Files.exists(p), name + " missing - run export/make_fixtures.py (see README)");
        return p;
    }

    static String text(String name) throws IOException { return new String(Files.readAllBytes(need(name)), StandardCharsets.UTF_8); }

    static Object json(String name) throws IOException { return MiniJson.parse(text(name)); }

    static Calib calib() throws IOException { return Calib.parse(text("rv_live_calib.json")); }

    static ByteBuffer bin(String name) throws IOException { return ByteBuffer.wrap(Files.readAllBytes(need(name))).order(ByteOrder.LITTLE_ENDIAN); }
}
