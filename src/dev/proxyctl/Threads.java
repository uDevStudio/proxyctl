package dev.proxyctl;

import java.util.*;

final class Threads {
    static List<Thread> snapshot() {
        ThreadGroup group = Thread.currentThread().getThreadGroup();
        while (group.getParent() != null) group = group.getParent();
        int capacity = Math.max(64, group.activeCount() * 2 + 16);
        while (true) {
            Thread[] threads = new Thread[capacity];
            int count = group.enumerate(threads, true);
            if (count < capacity) return Arrays.asList(Arrays.copyOf(threads, count));
            if (capacity >= 1_048_576) throw new IllegalStateException("Platform thread enumeration limit exceeded");
            capacity = Math.min(1_048_576, capacity * 2);
        }
    }
}
