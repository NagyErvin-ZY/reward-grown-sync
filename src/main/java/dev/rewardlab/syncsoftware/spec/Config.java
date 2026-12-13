package dev.rewardlab.syncsoftware.spec;

import java.nio.file.Path;
import java.util.List;

/**
 * A valid configuration.
 *
 * @param statsFile the statistics file, or null when there is none
 * @param connections the connection blocks
 * @param routes the routes, in the order of the file
 */
public record Config(Path statsFile, Connections connections, List<RouteSpec> routes) {
}
