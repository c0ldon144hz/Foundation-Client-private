package dev.foundation.settings;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import dev.foundation.protocol.Wire;

public record ClientSettings(int port, byte[] token) {
    public ClientSettings {
        token = token.clone();
    }
    @Override public byte[] token() { return token.clone(); }

    public static Path defaultPath() {
        String override = System.getProperty("client.config");
        if (override != null) return Path.of(override).toAbsolutePath();
        String local = System.getenv("LOCALAPPDATA");
        if (local == null || local.isBlank())
            throw new IllegalArgumentException("Set -Dclient.config=/path/to/client.properties");
        return Path.of(local, "InjectableClient", "client.properties");
    }

    public static ClientSettings load(Path path) throws IOException {
        if (!Files.isRegularFile(path))
            throw new IOException("Configuration missing: " + path + ". Run scripts/init-config.ps1 first.");
        if (Files.size(path) > 4096) throw new IOException("Configuration exceeds 4096 bytes");
        Map<String, String> values = new HashMap<>();
        for (String raw : Files.readAllLines(path, java.nio.charset.StandardCharsets.US_ASCII)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] pair = line.split("=", -1);
            if (pair.length != 2 || !Set.of("port", "token").contains(pair[0].trim()) ||
                values.putIfAbsent(pair[0].trim(), pair[1].trim()) != null)
                throw new IOException("Invalid, duplicate, or unknown configuration key");
        }
        String portText = values.getOrDefault("port", "");
        if (!portText.matches("[0-9]{1,5}")) throw new IOException("port must be 1024 through 65535");
        int port = Integer.parseInt(portText);
        if (port < 1024 || port > 65535) throw new IOException("port must be 1024 through 65535");
        String token = values.getOrDefault("token", "");
        if (!Wire.isHex(token)) throw new IOException("token must be 64 lowercase hex characters; run init-config.ps1");
        return new ClientSettings(port, HexFormat.of().parseHex(token));
    }
}
