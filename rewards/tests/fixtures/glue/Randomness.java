package com.example.glue;

import java.security.SecureRandom;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import static java.util.UUID.randomUUID;

class Randomness {
    private static final SecureRandom SECURE = new SecureRandom();           // positive (line 11)
    private final Random seeded = new Random(42L);                           // negative: fixed seed
    private final Random clockSeeded = new Random(System.currentTimeMillis()); // positive (line 13)

    String ids() {
        String a = UUID.randomUUID().toString();                              // positive (line 16)
        String b = java.util.UUID.randomUUID().toString();                    // positive (line 17)
        String c = randomUUID().toString();                                   // positive (line 18)
        double d = Math.random();                                             // positive (line 19)
        int e = ThreadLocalRandom.current().nextInt(10);                      // positive (line 20)
        String f = "job-" + System.nanoTime();                                // positive (line 21)
        long stamp = System.nanoTime();
        String g = String.valueOf(stamp);                                     // positive: nanoTime at line 22
        Random h = new Random();                                              // positive (line 24)
        SplittableRandom i = new SplittableRandom();                          // positive (line 25)
        UUID j = UUID.fromString("00000000-0000-0000-0000-000000000000");     // negative: fixed value
        return a + b + c + d + e + f + g + h + i + j;
    }

    long elapsed(Runnable r) {
        long start = System.nanoTime();                                       // negative: elapsed time
        r.run();
        long tookNanos = System.nanoTime() - start;                           // negative: subtraction
        if (System.nanoTime() > deadline) {                                   // negative: comparison
            return -1;
        }
        timer.record(System.nanoTime() - start);                              // negative: subtraction
        return tookNanos;
    }

    long deadline;

    void schedule(Clock clock) {
        deadline = System.nanoTime();                                         // negative: cannot tell
        holder.setStart(System.nanoTime());                                   // negative: cannot tell
    }

    Random injected(long seed) {
        return new Random(seed);                                              // negative: injected seed
    }

    double notTheJdk(MyMath Math) {
        return Math.round(1.5);                                               // negative: other method
    }
}
