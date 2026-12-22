package dev.foundation.tests;

public final class AgentLoadProbe {
    private AgentLoadProbe() {}
    public static void main(String[] args) {
        if (!Boolean.getBoolean("foundation.startupAgent")) throw new AssertionError("premain did not run");
    }
}
