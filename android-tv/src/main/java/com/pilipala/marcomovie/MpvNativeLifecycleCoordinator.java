package com.pilipala.marcomovie;

import java.util.concurrent.TimeUnit;

/**
 * Pure-JVM lifecycle coordinator serializing libmpv native singleton creation and async
 * destruction without ever blocking the Android main thread.
 */
class MpvNativeLifecycleCoordinator {
    private final Object stateLock = new Object();
    private final Object nativeLock;
    private boolean active;
    private boolean destroying;
    private long generation;

    MpvNativeLifecycleCoordinator(Object nativeLock) {
        this.nativeLock = nativeLock;
    }

    long acquireCreateLease(long waitBudgetMs, MpvPlayer.CancelCheck cancelled)
            throws MpvPlayer.MpvBusyTimeoutException, InterruptedException {
        long budgetNs = TimeUnit.MILLISECONDS.toNanos(Math.max(1L, waitBudgetMs));
        long deadlineNs = System.nanoTime() + budgetNs;
        synchronized (stateLock) {
            while (active || destroying) {
                if (cancelled != null && cancelled.isCancelled()) {
                    throw new InterruptedException("MPV creation cancelled");
                }
                long remainingNs = deadlineNs - System.nanoTime();
                if (remainingNs <= 0L) {
                    throw new MpvPlayer.MpvBusyTimeoutException("旧 MPV 实例释放超时，回退兼容内核");
                }
                long sleepMs =
                        Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNs)));
                stateLock.wait(sleepMs);
            }
            if (cancelled != null && cancelled.isCancelled()) {
                throw new InterruptedException("MPV creation cancelled");
            }
            active = true;
            generation++;
            return generation;
        }
    }

    long tryAcquireCreateLeaseImmediate() throws MpvPlayer.MpvBusyTimeoutException {
        synchronized (stateLock) {
            if (active || destroying) {
                throw new MpvPlayer.MpvBusyTimeoutException("旧 MPV 实例正在释放，避免阻塞主线程");
            }
            active = true;
            generation++;
            return generation;
        }
    }

    void abortCreateLease(long gen) {
        synchronized (stateLock) {
            if (active && generation == gen) {
                active = false;
                stateLock.notifyAll();
            }
        }
    }

    void enqueueCommand(long gen, java.util.concurrent.Executor worker, Runnable command) {
        worker.execute(
                () -> {
                    synchronized (nativeLock) {
                        synchronized (stateLock) {
                            if (!active || generation != gen) return;
                        }
                        command.run();
                    }
                });
    }

    java.util.concurrent.Future<?> scheduleDestroy(
            long gen, java.util.concurrent.ExecutorService pool, final Runnable nativeDestroy) {
        synchronized (stateLock) {
            if (!active || generation != gen) {
                return null;
            }
            active = false;
            destroying = true;
        }
        return pool.submit(
                () -> {
                    try {
                        synchronized (nativeLock) {
                            nativeDestroy.run();
                        }
                    } catch (RuntimeException err) {
                        AppLog.w("MpvPlayer", "nativeDestroy failed", err);
                    } finally {
                        synchronized (stateLock) {
                            destroying = false;
                            stateLock.notifyAll();
                        }
                    }
                });
    }

    void awaitIdle(long timeoutMs) {
        long deadlineNs =
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(10L, timeoutMs));
        synchronized (stateLock) {
            while (destroying) {
                long remainingNs = deadlineNs - System.nanoTime();
                if (remainingNs <= 0L) return;
                long sleepMs =
                        Math.min(50L, Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNs)));
                try {
                    stateLock.wait(sleepMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    boolean isActive() {
        synchronized (stateLock) {
            return active;
        }
    }

    boolean isDestroying() {
        synchronized (stateLock) {
            return destroying;
        }
    }

    boolean isBusy() {
        synchronized (stateLock) {
            return active || destroying;
        }
    }
}
