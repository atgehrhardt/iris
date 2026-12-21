package com.limelight.computers;

import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.ComputerDetails.AddressTuple;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class ParallelPollTest {
    private final ComputerDetails host = new ComputerDetails();
    private final AddressTuple lan = new AddressTuple("192.168.1.12", 47989);
    private final AddressTuple vpn = new AddressTuple("100.64.1.12", 47989);

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test(timeout = 2000)
    public void vpnSuccessDoesNotWaitForStalledLan() throws InterruptedException {
        host.localAddress = lan;
        host.manualAddress = vpn;
        CountDownLatch lanStarted = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);
        ComputerDetails result = ParallelPoll.run(host, 0, attempt -> {
            if (attempt.address.equals(lan)) {
                attempt.onCancel(cancelled::countDown);
                lanStarted.countDown();
                await(cancelled);
                return null;
            }
            await(lanStarted);
            return new ComputerDetails();
        });
        assertEquals(vpn, result.activeAddress);
        assertEquals(0, cancelled.getCount());
    }

    @Test(timeout = 2000)
    public void preferLanWhenBothRoutesRespond() throws InterruptedException {
        host.localAddress = lan;
        host.manualAddress = vpn;
        CountDownLatch vpnReady = new CountDownLatch(1);
        ComputerDetails result = ParallelPoll.run(host, 0, attempt -> {
            if (attempt.address.equals(lan)) {
                await(vpnReady);
            } else {
                vpnReady.countDown();
            }
            return new ComputerDetails();
        });
        assertEquals(lan, result.activeAddress);
    }

    @Test(timeout = 2000)
    public void failedAddressesDoNotMaskLaterSuccess() throws InterruptedException {
        host.localAddress = lan;
        host.manualAddress = vpn;
        host.ipv6Address = new AddressTuple("2001:db8::1", 47989);
        ComputerDetails result = ParallelPoll.run(host, 0, attempt ->
                attempt.address.equals(host.ipv6Address) ? new ComputerDetails() : null);
        assertEquals(host.ipv6Address, result.activeAddress);
    }

    @Test(timeout = 2000)
    public void probeEachDistinctAddressAndPortOnce() throws InterruptedException {
        AtomicInteger calls = new AtomicInteger();
        assertNull(ParallelPoll.run(host, 0, attempt -> failProbe(calls)));
        assertEquals(0, calls.get());

        host.localAddress = lan;
        host.manualAddress = new AddressTuple(lan.address, lan.port);
        host.remoteAddress = new AddressTuple(lan.address, 48000);
        assertNull(ParallelPoll.run(host, 0, attempt -> failProbe(calls)));
        assertEquals(2, calls.get());
    }

    private static ComputerDetails failProbe(AtomicInteger calls) {
        calls.incrementAndGet();
        return null;
    }

    @Test(timeout = 2000)
    public void quickPollBoundsStalledRequestsAndAllowsAnotherTry() throws InterruptedException {
        host.manualAddress = vpn;
        CountDownLatch stalled = new CountDownLatch(1);
        assertNull(ParallelPoll.run(host, 100, attempt -> {
            await(stalled);
            return null;
        }));
        assertEquals(vpn, ParallelPoll.run(host, 0, attempt -> new ComputerDetails()).activeAddress);
    }

    @Test(timeout = 2000)
    public void networkChangeInterruptsPendingPollAndCancelsRequest() throws InterruptedException {
        host.manualAddress = vpn;
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread polling = new Thread(() -> {
            try {
                ParallelPoll.run(host, 0, attempt -> {
                    attempt.onCancel(cancelled::countDown);
                    started.countDown();
                    await(cancelled);
                    return null;
                });
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
        });
        polling.start();
        started.await();
        polling.interrupt();
        polling.join();
        assertTrue(interrupted.get());
        assertEquals(0, cancelled.getCount());
    }

    @Test
    public void stalePollCannotReleaseAppListOnNewNetwork() {
        PollingTuple tuple = new PollingTuple(host, new Thread());
        assertFalse(tuple.readyForApps());
        Thread old = tuple.thread;
        tuple.confirmedThread = old;
        assertTrue(tuple.readyForApps());

        tuple.stopPolling();
        assertFalse(tuple.readyForApps());
        tuple.thread = new Thread();
        tuple.confirmedThread = old;
        assertFalse(tuple.readyForApps());
        tuple.confirmedThread = tuple.thread;
        assertTrue(tuple.readyForApps());
    }
}
