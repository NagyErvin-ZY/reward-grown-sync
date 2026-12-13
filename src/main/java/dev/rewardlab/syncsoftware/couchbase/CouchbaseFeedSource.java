package dev.rewardlab.syncsoftware.couchbase;

import dev.rewardlab.syncsoftware.couchbase.CouchbaseDocuments.Found;
import dev.rewardlab.syncsoftware.engine.Incoming;
import dev.rewardlab.syncsoftware.engine.Source;
import dev.rewardlab.syncsoftware.spec.Connections;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads a feed: the entries {@code feed::1}, {@code feed::2}, ... have no gaps, so the reader reads the next
 * number until an entry is missing. The position of the route is a document of its own.
 */
public final class CouchbaseFeedSource implements Source {

    /** The lane of a feed. */
    static final String LANE = "feed";

    private static final int BATCH = 100;

    private final CouchbaseSession session;
    private final String route;
    private final String feed;
    private long cursor = -1;

    public CouchbaseFeedSource(Connections.Couchbase settings, String route, String feed) {
        this(new CouchbaseSession(settings), route, feed);
    }

    CouchbaseFeedSource(CouchbaseSession session, String route, String feed) {
        this.session = session;
        this.route = route;
        this.feed = feed;
    }

    @Override
    public List<Incoming> poll() {
        try {
            return readAvailable(session.documents());
        } catch (RuntimeException failure) {
            session.reset();
            throw failure;
        }
    }

    @Override
    public void commit(Incoming incoming) {
        try {
            session.documents().upsert(CouchbaseKeys.routeCursor(route),
                    CouchbaseDocuments.numbered(incoming.position()));
            cursor = incoming.position();
        } catch (RuntimeException failure) {
            session.reset();
            throw failure;
        }
    }

    @Override
    public void close() {
        session.reset();
    }

    private List<Incoming> readAvailable(CouchbaseDocuments documents) {
        if (cursor < 0) {
            cursor = savedCursor(documents);
        }
        List<Incoming> items = new ArrayList<>();
        long number = cursor;
        while (items.size() < BATCH) {
            Found entry = documents.get(CouchbaseKeys.feedEntry(feed, number + 1));
            if (entry == null) {
                break;
            }
            number++;
            items.add(CouchbaseEntries.toIncoming(feed, number, entry));
        }
        return items;
    }

    private long savedCursor(CouchbaseDocuments documents) {
        Found saved = documents.get(CouchbaseKeys.routeCursor(route));
        return saved == null ? 0 : saved.json().path("n").asLong();
    }
}
