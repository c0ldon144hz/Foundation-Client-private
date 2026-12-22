package dev.foundation.protocol;

import java.io.*;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class Wire {
    public static final String VERSION = "1";
    public static final int MAX_FRAME = 512;
    private static final SecureRandom RANDOM = new SecureRandom();
    private Wire() {}

    public static String nonce() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static boolean isHex(String value) {
        return value.matches("[0-9a-f]{64}");
    }

    public static String proof(byte[] key, String role, String client, String server) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(
                (role + "|" + VERSION + "|" + client + "|" + server)
                    .getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", e);
        }
    }

    public static boolean sameProof(String actual, String expected) {
        return isHex(actual) && MessageDigest.isEqual(
            HexFormat.of().parseHex(actual), HexFormat.of().parseHex(expected));
    }

    public static String read(Socket socket, int timeoutMillis) throws IOException {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        StringBuilder line = new StringBuilder();
        InputStream in = socket.getInputStream();
        while (true) {
            long remaining = (deadline - System.nanoTime()) / 1_000_000L;
            if (remaining <= 0) throw new SocketTimeoutException("Frame deadline exceeded");
            socket.setSoTimeout((int) Math.max(1, remaining));
            int b = in.read();
            if (b < 0) throw new EOFException("Peer disconnected");
            if (b == '\n') return line.toString();
            if (b < 32 || b > 126 || line.length() >= MAX_FRAME)
                throw new ProtocolException("MALFORMED");
            line.append((char) b);
        }
    }

    public static void write(Socket socket, String frame) throws IOException {
        socket.getOutputStream().write((frame + "\n").getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
    }

    public static final class ProtocolException extends IOException {
        private static final long serialVersionUID = 1L;
        public ProtocolException(String code) { super(code); }
    }
}
