package routeengine.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

@Command(name = "pfx", description = "Build, measure and check the routing engine.",
        mixinStandardHelpOptions = true,
        subcommands = {BuildGraph.class, GraphStats.class, LoadOnce.class, PlantedBugs.class,
                QueryBench.class, RouteCommand.class})
public final class Main {
    public static void main(String[] args) {
        System.exit(new CommandLine(new Main()).execute(args));
    }
}
