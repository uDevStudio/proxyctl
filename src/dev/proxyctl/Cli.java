package dev.proxyctl;

import java.nio.file.*;
import java.util.*;

record Cli(String pid, String op, Properties request) {
    static Cli parse(String[] args) throws Exception {
        if (args.length == 0) return new Cli(null, "help", new Properties());
        if (Set.of("help", "jvms").contains(args[0])) {
            if (args.length != 1) throw new IllegalArgumentException(args[0] + " takes no arguments");
            return new Cli(null, args[0], new Properties());
        }
        if (args.length < 2 || !args[0].matches("[0-9]+")) throw new IllegalArgumentException("Expected a positive numeric PID and operation; use help");
        long numeric;
        try { numeric = Long.parseLong(args[0]); } catch (NumberFormatException e) { throw new IllegalArgumentException("PID is out of range"); }
        if (numeric <= 0) throw new IllegalArgumentException("PID must be positive");
        String op = args[1];
        if (!Set.of("list", "inspect", "load", "unload", "reload", "audit").contains(op)) throw new IllegalArgumentException("Unknown operation: " + op);
        Properties request = new Properties(); request.setProperty("op", op); request.setProperty("timeout", "60");
        List<String> positional = new ArrayList<>(); Set<String> seen = new HashSet<>();
        for (int i = 2; i < args.length; i++) {
            String argument = args[i];
            if (!argument.startsWith("--")) { positional.add(argument); continue; }
            if (!Set.of("--gc", "--online", "--json", "--port", "--timeout").contains(argument)) throw new IllegalArgumentException("Unknown option: " + argument);
            if (!seen.add(argument)) throw new IllegalArgumentException("Duplicate option: " + argument);
            if (Set.of("--gc", "--online", "--json").contains(argument)) request.setProperty(argument.substring(2), "true");
            else {
                if (++i == args.length) throw new IllegalArgumentException(argument + " requires a value");
                int number;
                try { number = Integer.parseInt(args[i]); } catch (NumberFormatException e) { throw new IllegalArgumentException("Invalid integer for " + argument); }
                int maximum = argument.equals("--port") ? 65535 : 600;
                if (number < 1 || number > maximum) throw new IllegalArgumentException(argument + " must be 1.." + maximum);
                request.setProperty(argument.substring(2), Integer.toString(number));
            }
        }
        int minimum = Set.of("inspect", "load", "unload", "reload").contains(op) ? 1 : 0;
        int maximum = op.equals("reload") ? 2 : minimum;
        if (positional.size() < minimum || positional.size() > maximum) throw new IllegalArgumentException("Invalid arguments for " + op);
        if (seen.contains("--gc") && !op.equals("audit")) throw new IllegalArgumentException("--gc requires audit");
        if (seen.contains("--online") && !Set.of("load", "unload", "reload").contains(op)) throw new IllegalArgumentException("--online requires a mutation");
        if (!positional.isEmpty()) request.setProperty("target", positional.get(0));
        if (positional.size() == 2) request.setProperty("replacement", positional.get(1));
        return new Cli(Long.toString(numeric), op, request);
    }
}
