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
        RetirementHistory history = new RetirementHistory(1); history.add("p", held);
        require(!history.snapshot().get(0).confirmed(), "Natural GC counters must not prove retention");
        long cutoff = history.probe(); history.confirm(cutoff);
        require(history.snapshot().get(0).confirmed(), "Explicit probe marks only existing live entries");
        try { history.requireCapacity(1); throw new AssertionError("Capacity guard"); } catch (IllegalStateException expected) { }
        require(history.snapshot().size() == 1, "Capacity failure leaves history unchanged");
        RetirementHistory newer = new RetirementHistory(2);
        long before = newer.probe(); newer.add("p", held); newer.confirm(before);
        require(!newer.snapshot().get(0).confirmed(), "Probe must not classify loaders retired during GC");
        Properties longText = new Properties(); longText.setProperty("path", "path/" + "\u0416".repeat(4000));
        require(Wire.bytes(longText).length < 9000, "UTF-8 transport avoids Properties escaping");
        require(Wire.decode(Wire.encode(longText)).equals(longText), "Long Unicode frame");
        for (byte[] invalidFrame : List.of(new byte[0], new byte[]{0,0,0,-1}, new byte[]{0,0,0,0,1})) {
            try { Wire.parse(invalidFrame); throw new AssertionError("Invalid frame accepted"); } catch (java.io.IOException expected) { }
        }
        try { new Operation(0).remaining(); throw new AssertionError("Expired deadline"); } catch (TimeoutException expected) { }
        require(Threads.snapshot().contains(Thread.currentThread()), "Platform thread enumeration");
        System.out.println("{\"status\":\"OK\",\"json\":" + Wire.json(original.getProperty("unicode")) + "}");
    }
}
