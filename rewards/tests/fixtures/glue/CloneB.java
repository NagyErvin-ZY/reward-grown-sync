package com.example.glue;

import java.util.ArrayList;
import java.util.List;

class CloneB {
    List<String> exportUsers(Repo repo, int max) {
        // Type-2 clone of CloneA.exportOrders: other names and literals.
        List<String> lines = new ArrayList<>();
        int total = repo.count("users");
        String title = "name,mail," + total;
        lines.add(title);
        for (User u : repo.users(max)) {
            lines.add(u.name() + ";" + u.mail());
        }
        log.info("exported {} users", lines.size());
        return lines;
    }

    void register(Lifecycle lifecycle) {
        lifecycle.manage(new Service("one", 1, false));
        lifecycle.manage(new Service("two", 2, false));
        lifecycle.manage(new Service("three", 3, false));
        lifecycle.manage(new Service("four", 4, false));
        lifecycle.manage(new Service("five", 5, false));
    }

    void small() {
        x = 7;
        y = 8;
        z = x + y;
        w = z * 2;
        v = w - 1;
    }

    int score(Item i) {
        int base = i.weight() * 3 + i.bonus("x");
        int extra = i.extra(base, "y") + base;
        if (extra > 10) { extra = 10; }
        log.debug("score {} {}", base, extra);
        return base + extra;
    }
}
