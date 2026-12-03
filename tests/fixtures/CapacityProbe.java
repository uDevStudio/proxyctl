package fixture;

import com.sun.tools.attach.VirtualMachine;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.*;
import java.util.*;

public final class CapacityProbe {
    private static final List<ClassLoader> held = new ArrayList<>();
    public static void agentmain(String ignored, Instrumentation instrumentation) throws Exception {
        Class<?> agent = Arrays.stream(instrumentation.getAllLoadedClasses()).filter(type -> type.getName().equals("dev.proxyctl.Agent")).findFirst().orElseThrow();
        Field field = agent.getDeclaredField("retired"); field.setAccessible(true);
        Object history = field.get(null);
        Method add = history.getClass().getDeclaredMethod("add", String.class, ClassLoader.class); add.setAccessible(true);
        for (int i = 0; i < 128; i++) {
            ClassLoader loader = new ClassLoader() { };
            held.add(loader); add.invoke(history, "capacity-probe", loader);
        }
    }
    public static void main(String[] args) throws Exception {
        VirtualMachine vm = VirtualMachine.attach(args[0]);
        try { vm.loadAgent(args[1]); } finally { vm.detach(); }
    }
}
