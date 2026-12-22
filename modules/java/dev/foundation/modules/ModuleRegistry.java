package dev.foundation.modules;

import java.time.Instant;
import java.util.*;

/** Session-scoped diagnostic modules. No world access or gameplay behavior. */
public final class ModuleRegistry {
    public record State(String id, long revision, boolean enabled, int value, String choice, String keybind) {
        public String fields() { return id + " " + revision + " " + (enabled ? "1" : "0") + " " + value + " " + choice + " " + keybind; }
    }
    public record Event(long sequence, long epochSeconds, String code) {
        public String frame() { return "EVENT 1 " + sequence + " " + epochSeconds + " " + code; }
    }
    private final Map<String, State> states = new LinkedHashMap<>();
    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private long sequence, pingCount;
    private final long started = System.nanoTime();

    public ModuleRegistry() {
        states.put("monitor", new State("monitor", 0, true, 1000, "compact", "None"));
        states.put("activity-log", new State("activity-log", 0, true, 32, "normal", "None"));
    }
    public synchronized List<State> snapshot() { return List.copyOf(states.values()); }
    public synchronized List<Event> events() { return List.copyOf(events); }
    public synchronized String stats() {
        return "STATS 1 " + pingCount + " " + ((System.nanoTime() - started) / 1_000_000L) + " " + events.size();
    }
    public synchronized void event(String code) {
        State log = states.get("activity-log");
        if (!log.enabled()) return;
        events.addLast(new Event(++sequence, Instant.now().getEpochSecond(), code));
        trim(log.value());
    }
    private void trim(int count) { while (events.size() > count) events.removeFirst(); }
    public synchronized void ping() {
        if (states.get("monitor").enabled()) ++pingCount;
        if (states.get("activity-log").choice().equals("verbose")) event("PING");
    }
    public synchronized String set(String[] command) {
        String request = command.length > 2 && command[2].matches("[0-9]{1,12}") ? command[2] : "0";
        if (command.length != 7 || !command[0].equals("SET") || !command[1].equals("1")) return reject(request, "MALFORMED");
        if (!request.equals(command[2])) return reject(request, "MALFORMED");
        State current = states.get(command[3]);
        if (current == null) return reject(request, "UNKNOWN_MODULE");
        if (!command[4].matches("[0-9]{1,12}")) return reject(request, "MALFORMED");
        if (Long.parseLong(command[4]) != current.revision()) return reject(request, "CONFLICT");
        boolean enabled = current.enabled(); int number = current.value(); String choice = current.choice(), key = current.keybind();
        String value = command[6];
        switch (command[5]) {
            case "enabled":
                if (!value.equals("0") && !value.equals("1")) return reject(request, "INVALID_VALUE");
                enabled = value.equals("1"); break;
            case "value":
                if (!value.matches("[0-9]{1,5}")) return reject(request, "INVALID_VALUE");
                number = Integer.parseInt(value);
                int min = current.id().equals("monitor") ? 250 : 10;
                int max = current.id().equals("monitor") ? 2000 : 100;
                if (number < min || number > max) return reject(request, "OUT_OF_RANGE");
                break;
            case "choice":
                Set<String> options = current.id().equals("monitor") ? Set.of("compact", "detailed") : Set.of("normal", "verbose");
                if (!options.contains(value)) return reject(request, "INVALID_VALUE");
                choice = value; break;
            case "keybind":
                if (!value.matches("None|(?:Ctrl\\+)?(?:Shift\\+)?(?:Alt\\+)?(?:[A-Z]|F(?:[1-9]|1[0-2]))")) return reject(request, "INVALID_VALUE");
                if (!value.equals("None")) {
                    for (State other : states.values())
                        if (!other.id().equals(current.id()) && other.keybind().equals(value)) return reject(request, "KEY_CONFLICT");
                }
                key = value; break;
            default: return reject(request, "UNKNOWN_FIELD");
        }
        State next = new State(current.id(), current.revision() + 1, enabled, number, choice, key);
        states.put(next.id(), next);
        trim(states.get("activity-log").value());
        event("SETTING_UPDATED");
        return "ACK 1 " + request + " " + next.fields();
    }
    private String reject(String request, String reason) { event("SETTING_REJECTED"); return "REJECT 1 " + request + " " + reason; }
}
