package com.wallet.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

final class ConcurrentCalls {
    private ConcurrentCalls() {
    }

    static <T> List<T> runTogether(int count, Callable<T> operation) throws Exception {
        return runTogether(Collections.nCopies(count, operation));
    }

    static <T> List<T> runTogether(List<Callable<T>> operations) throws Exception {
        CountDownLatch ready = new CountDownLatch(operations.size());
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(operations.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> operation : operations) {
                futures.add(workers.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("Concurrent test start was not released.");
                    }
                    return operation.call();
                }));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).as("all workers ready").isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS));
            }
            return results;
        } finally {
            workers.shutdownNow();
            assertThat(workers.awaitTermination(10, TimeUnit.SECONDS)).as("all workers terminated").isTrue();
        }
    }
}
