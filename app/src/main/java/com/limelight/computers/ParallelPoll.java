package com.limelight.computers;

import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.ComputerDetails.AddressTuple;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Race the host's addresses, giving preferred routes a short head start on selection. */
final class ParallelPoll {
    private static final long PREFERENCE_NS = TimeUnit.MILLISECONDS.toNanos(100);

    interface Probe {
        ComputerDetails query(Attempt attempt);
    }

    static final class Attempt {
        final AddressTuple address;
        private final Thread thread;
        private volatile Runnable cancelRequest;
        private ComputerDetails result;
        private boolean received;

        Attempt(AddressTuple address, Probe probe, BlockingQueue<Attempt> completed) {
            this.address = address;
            thread = new Thread(() -> {
                try {
                    result = probe.query(this);
                } finally {
                    completed.add(this);
                }
            }, "Parallel PC Poll");
        }

        void onCancel(Runnable cancelRequest) {
            this.cancelRequest = cancelRequest;
        }

        private void cancel() {
            thread.interrupt();
            Runnable cancel = cancelRequest;
            if (cancel != null) {
                cancel.run();
            }
        }
    }

    // A zero budget lets the HTTP client's normal timeouts apply.
    static ComputerDetails run(ComputerDetails host, long budgetMs, Probe probe) throws InterruptedException {
        BlockingQueue<Attempt> completed = new LinkedBlockingQueue<>();
        List<Attempt> attempts = new ArrayList<>();
        HashSet<AddressTuple> seen = new HashSet<>();
        for (AddressTuple address : new AddressTuple[] {
                host.localAddress, host.manualAddress, host.remoteAddress, host.ipv6Address}) {
            if (address != null && seen.add(address)) {
                attempts.add(new Attempt(address, probe, completed));
            }
        }

        long start = System.nanoTime();
        long budget = budgetMs > 0 ? TimeUnit.MILLISECONDS.toNanos(budgetMs) : Long.MAX_VALUE;
        Attempt best = null;
        try {
            for (Attempt attempt : attempts) {
                attempt.thread.start();
            }
            for (int remaining = attempts.size(); remaining > 0; remaining--) {
                long elapsed = System.nanoTime() - start;
                Attempt next = completed.poll(budget - elapsed, TimeUnit.NANOSECONDS);
                if (next == null) {
                    break;
                }
                next.received = true;
                if (best == null && next.result != null) {
                    // Never wait for a stale LAN route to time out once a VPN route works.
                    budget = Math.min(budget, System.nanoTime() - start + PREFERENCE_NS);
                }

                boolean pending = false;
                for (Attempt attempt : attempts) {
                    if (!attempt.received) {
                        pending = true;
                    } else if (attempt.result != null) {
                        best = attempt;
                        break;
                    }
                }
                if (best != null && !pending) {
                    break;
                }
            }
            if (best != null) {
                best.result.activeAddress = best.address;
                return best.result;
            }
            return null;
        } finally {
            for (Attempt attempt : attempts) {
                if (!attempt.received) {
                    attempt.cancel();
                }
            }
        }
    }
}
