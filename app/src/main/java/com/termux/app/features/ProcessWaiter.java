package com.termux.app.features;

import androidx.annotation.NonNull;

import java.util.concurrent.TimeUnit;

/** Waits for a process with a timeout on all Android versions. Free of Android state, so it can be tested. */
final class ProcessWaiter {

    private ProcessWaiter() {}

    /**
     * Wait at most {@code timeoutMillis} for {@code process} to exit, and return whether it exited.
     * {@link Process#waitFor(long, TimeUnit)} needs Android 8, so poll on older versions.
     */
    static boolean waitFor(@NonNull Process process, long timeoutMillis) throws InterruptedException {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
            return process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (true) {
            try {
                process.exitValue();
                return true;
            } catch (IllegalThreadStateException e) {
                // Still running.
            }
            long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remainingMillis <= 0) return false;
            Thread.sleep(Math.min(remainingMillis, 50));
        }
    }

    /**
     * Wait at most {@code timeoutMillis} in all for {@code threads} to finish, and return whether
     * all finished. Used for the threads reading the output of a process, which a background
     * child of the process can keep open after the process exited or was killed.
     */
    static boolean join(long timeoutMillis, @NonNull Thread... threads) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        for (Thread thread : threads) {
            long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            // join(0) would wait forever.
            if (remainingMillis > 0) thread.join(remainingMillis);
        }
        for (Thread thread : threads)
            if (thread.isAlive()) return false;
        return true;
    }

    /** Kill {@code process}, with SIGKILL where the API exists, since it may ignore SIGTERM. */
    static void destroy(@NonNull Process process) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
            process.destroyForcibly();
        else
            process.destroy();
    }

}
