package com.studyhub.ui;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded executor pool (3 concurrent transfers) so dropping a folder of files
 * never spawns unbounded threads.
 */
public class FileTransferManager {

    private final AtomicInteger seq = new AtomicInteger(1);
    private final ExecutorService pool = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "FileTransfer-Worker-" + seq.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    public void submit(Runnable task) {
        if (!pool.isShutdown()) {
            pool.submit(task);
        }
    }

    public void shutdown() {
        pool.shutdownNow();
    }
}
