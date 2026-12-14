package com.example.glue;

import java.util.ArrayList;
import java.util.List;

class CloneA {
    List<String> exportOrders(Store store, int limit) {
        List<String> rows = new ArrayList<>();
        int count = store.count("orders");
        String header = "id,total," + count;
        rows.add(header);
        for (Order o : store.orders(limit)) {
            rows.add(o.id() + "," + o.total());
        }
        log.info("exported {} orders", rows.size());
        return rows;
    }

    // Negative: a list of registrations repeats one shape; it is not a clone.
    void register(Lifecycle lifecycle) {
        lifecycle.manage(new Service("alpha", 1, true));
        lifecycle.manage(new Service("beta", 2, true));
        lifecycle.manage(new Service("gamma", 3, true));
        lifecycle.manage(new Service("delta", 4, true));
        lifecycle.manage(new Service("eps", 5, true));
        lifecycle.manage(new Service("zeta", 6, true));
    }

    // Negative: five short statements, fewer than 40 tokens.
    void small() {
        a = 1;
        b = 2;
        c = a + b;
        d = c * 2;
        e = d - 1;
    }

    // Negative: same shape as small code in CloneB except one operator.
    int score(Item i) {
        int base = i.weight() * 3 + i.bonus("x");
        int extra = i.extra(base, "y") - base;
        if (extra > 10) { extra = 10; }
        log.debug("score {} {}", base, extra);
        return base + extra;
    }
}
