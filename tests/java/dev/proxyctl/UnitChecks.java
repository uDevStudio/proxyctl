package dev.proxyctl;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.TimeoutException;

public final class UnitChecks {
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
    public static void main(String[] args) throws Exception {
        require(Cli.parse(new String[]{"000123", "list", "--json"}).pid().equals("123"), "PID normalization");
        require(Cli.parse(new String[]{"1", "reload", "fixture", "--timeout", "120"}).request().getProperty("timeout").equals("120"), "Total timeout");
        String[][] invalid = {{"0", "list"}, {"999999999999999999999999", "list"}, {"1", "typo"}, {"1", "list", "a", "b"}, {"1", "unload"}, {"1", "audit", "--online"}, {"1", "list", "--gc"}, {"1", "list", "--port", "65536"}, {"1", "load", "a", "--timeout", "0"}, {"1", "list", "--json", "--json"}, {"jvms", "bad"}};
        for (String[] command : invalid) {
            try { Cli.parse(command); throw new AssertionError("Accepted invalid arguments: " + Arrays.toString(command)); }
            catch (IllegalArgumentException expected) { }
        }
        Properties original = new Properties(); original.setProperty("unicode", "text\n\"\\\u0001\u20ac");
        require(Wire.decode(Wire.encode(original)).equals(original), "Protocol round trip");
        require(Wire.json("\"\\\n\r\t\u0001").equals("\"\\\"\\\\\\n\\r\\t\\u0001\""), "JSON escaping");
        ClassLoader held = new ClassLoader() { };
        var entry = new RetirementHistory.Retired("p", new WeakReference<>(held), 0, Map.of("Old", 7L));
        require(!entry.survived(Map.of("Old", 7L)), "No collection is not a leak");
        require(entry.survived(Map.of("Old", 8L)), "Old collection survival");
        require(!entry.survived(Map.of()), "Unknown collector must not count");
        RetirementHistory history = new RetirementHistory(1); history.add("p", held);
        try { history.requireCapacity(1); throw new AssertionError("Capacity guard"); } catch (IllegalStateException expected) { }
        require(history.snapshot().size() == 1, "Capacity failure leaves history unchanged");
        try { new Operation(0).remaining(); throw new AssertionError("Expired deadline"); } catch (TimeoutException expected) { }
        require(Threads.snapshot().contains(Thread.currentThread()), "Platform thread enumeration");
        System.out.println("{\"status\":\"OK\",\"json\":" + Wire.json(original.getProperty("unicode")) + "}");
    }
}
