package dev.rewardlab.syncsoftware.engine;

import dev.rewardlab.syncsoftware.spec.RouteSpec;
import dev.rewardlab.syncsoftware.spec.SinkSpec;

/** Opens the source and the sinks of a route. The wiring supplies the vendor classes. */
public interface EndpointFactory {

    Source source(RouteSpec route);

    Sink sink(SinkSpec target, String route);
}
