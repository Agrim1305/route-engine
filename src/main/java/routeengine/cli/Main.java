package routeengine.cli;

import java.nio.file.NoSuchFileException;
import picocli.CommandLine;
import picocli.CommandLine.Command;

@Command(name = "pfx", description = "Build, measure and check the routing engine.",
        mixinStandardHelpOptions = true,
        subcommands = {BuildGraph.class, GraphStats.class, LoadOnce.class, LoadPairs.class, LoadTest.class,
                PlantedBugs.class, QueryBench.class, RouteCommand.class, Serve.class, Verify.class,
        AStarStudy.class})
public final class Main {
    /** Exit status: 0 passed, 1 a check failed, 2 the command could not run. */
    static CommandLine commandLine() {
        return new CommandLine(new Main()).setExecutionExceptionHandler((error, command, parsed) -> {
            String problem = error instanceof NoSuchFileException ? "no such file: " + error.getMessage()
                    : error.getMessage() == null ? error.toString() : error.getMessage();
            command.getErr().println("pfx " + command.getCommandName() + ": " + problem);
            return 2;
        });
    }

    static void atLeast(int smallest, String option, int value) {
        if (value < smallest) {
            throw new IllegalArgumentException(option + " must be at least " + smallest + ", not " + value);
        }
    }

    public static void main(String[] args) {
        System.exit(commandLine().execute(args));
    }
}
