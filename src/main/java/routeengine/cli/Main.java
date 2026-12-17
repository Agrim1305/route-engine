package routeengine.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

@Command(name = "pfx", description = "Build, measure and check the routing engine.",
        mixinStandardHelpOptions = true,
        subcommands = {BuildGraph.class, GraphStats.class, LoadOnce.class, PlantedBugs.class,
                QueryBench.class, RouteCommand.class, Verify.class,
        AStarStudy.class})
public final class Main {
    /** Exit status: 0 passed, 1 a check failed, 2 the command could not run. */
    static CommandLine commandLine() {
        return new CommandLine(new Main()).setExecutionExceptionHandler((error, command, parsed) -> {
            command.getErr().println("pfx " + command.getCommandName() + ": " + error.getMessage());
            return 2;
        });
    }

    public static void main(String[] args) {
        System.exit(commandLine().execute(args));
    }
}
