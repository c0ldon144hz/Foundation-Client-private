package dev.foundation.protocol;

import java.util.UUID;

public final class InstanceIdentity {
    public static final long PID = ProcessHandle.current().pid();
    public static final long START = ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli();
    public static final String ID = UUID.randomUUID().toString();
    private InstanceIdentity() {}
    public static String frame() { return "IDENTITY 1 " + PID + " " + ID; }
}
