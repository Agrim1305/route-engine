package routeengine.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** Where a result came from: command, commit, machine, JDK and conditions. */
final class Stamp {
    private Stamp() {}

    static ObjectNode of(String command) {
        ObjectNode run = Output.JSON.createObjectNode();
        run.put("command", command);
        run.put("date", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        run.put("commit", shell("git", "rev-parse", "HEAD"));
        // Results and documents may be uncommitted; anything that can change behaviour may not.
        run.put("dirty", !shell("git", "status", "--porcelain", "--", "src", "scripts", "pom.xml",
                "pfx", "planted-bugs.json", "golden").isEmpty());
        run.put("machine", machine());
        run.put("jdk", System.getProperty("java.runtime.version") + " " + System.getProperty("java.vendor"));
        run.set("jvmFlags", Output.JSON.valueToTree(ManagementFactory.getRuntimeMXBean().getInputArguments()));
        run.put("power", shell("pmset", "-g", "batt").lines().findFirst().orElse("unknown"));
        run.put("loadAverage", shell("sysctl", "-n", "vm.loadavg"));
        return run;
    }

    private static String machine() {
        String memory = shell("sysctl", "-n", "hw.memsize");
        if (!memory.matches("\\d+")) {
            return System.getProperty("os.name") + " " + System.getProperty("os.arch") + ", "
                    + Runtime.getRuntime().availableProcessors() + " processors";
        }
        return shell("sysctl", "-n", "machdep.cpu.brand_string") + ", "
                + shell("sysctl", "-n", "hw.perflevel0.physicalcpu") + " performance + "
                + shell("sysctl", "-n", "hw.perflevel1.physicalcpu") + " efficiency cores, "
                + (Long.parseLong(memory) >> 30) + " GiB, macOS " + shell("sw_vers", "-productVersion");
    }

    /** The command's output, or "unknown" where it does not exist (CI runs on Linux). */
    private static String shell(String... command) {
        try {
            Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            return process.waitFor() == 0 ? out : "unknown";
        } catch (IOException e) {
            return "unknown";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "unknown";
        }
    }
}
