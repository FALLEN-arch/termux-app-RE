package com.termux.app.features;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link ProcessWaiter#waitFor} polls on Android 7, where Process#waitFor(long, TimeUnit)
 * doesn't exist. Unit tests run with SDK_INT 0, so they test that path.
 */
public class ProcessWaiterTest {

    @Test
    public void unitTestsUseThePollingPath() {
        assertEquals(0, android.os.Build.VERSION.SDK_INT);
    }

    @Test
    public void returnsTrueWhenTheProcessExitsInTime() throws Exception {
        Process process = new ProcessBuilder("sh", "-c", "sleep 0.2").start();
        long start = System.nanoTime();
        assertTrue(ProcessWaiter.waitFor(process, 5000));
        assertTrue("returned long after the process exited", (System.nanoTime() - start) / 1_000_000 < 3000);
        assertEquals(0, process.exitValue());
    }

    @Test
    public void returnsFalseWhenTheTimeoutPasses() throws Exception {
        Process process = new ProcessBuilder("sh", "-c", "sleep 30").start();
        try {
            long start = System.nanoTime();
            assertFalse(ProcessWaiter.waitFor(process, 300));
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
            assertTrue("waited " + elapsedMillis + " ms", elapsedMillis >= 250 && elapsedMillis < 3000);
        } finally {
            process.destroy();
        }
    }

    @Test
    public void joinIsBoundedWhenABackgroundChildKeepsTheOutputOpen() throws Exception {
        // The shell exits at once, but sleep, started in the background, keeps stdout open.
        Process process = new ProcessBuilder("sh", "-c", "sleep 30 & echo $!").start();
        StringBuilder output = new StringBuilder();
        Thread reader = new Thread(() -> {
            try (java.io.InputStream in = process.getInputStream()) {
                int c;
                while ((c = in.read()) != -1) synchronized (output) { output.append((char) c); }
            } catch (java.io.IOException e) {
                // Closed.
            }
        });
        reader.setDaemon(true);
        reader.start();
        try {
            assertEquals(0, process.waitFor());
            long start = System.nanoTime();
            assertFalse(ProcessWaiter.join(300, reader));
            long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
            assertTrue("waited " + elapsedMillis + " ms", elapsedMillis >= 250 && elapsedMillis < 3000);
        } finally {
            String pid;
            synchronized (output) { pid = output.toString().trim(); }
            if (!pid.isEmpty()) new ProcessBuilder("kill", pid).start().waitFor();
        }
        // Once the child is gone, the output ends.
        assertTrue(ProcessWaiter.join(5000, reader));
    }

    @Test
    public void joinReturnsAtOnceForFinishedThreads() throws Exception {
        Thread done = new Thread(() -> {});
        done.start();
        done.join();
        long start = System.nanoTime();
        assertTrue(ProcessWaiter.join(5000, done, done));
        assertTrue((System.nanoTime() - start) / 1_000_000 < 1000);
        // No time left is not "wait forever".
        Thread sleeping = new Thread(() -> {
            try {
                Thread.sleep(30000);
            } catch (InterruptedException e) {
                // Stopped.
            }
        });
        sleeping.setDaemon(true);
        sleeping.start();
        try {
            assertFalse(ProcessWaiter.join(0, sleeping));
        } finally {
            sleeping.interrupt();
        }
    }

    @Test
    public void destroyKillsTheProcess() throws Exception {
        Process process = new ProcessBuilder("sh", "-c", "sleep 30").start();
        ProcessWaiter.destroy(process);
        assertTrue(ProcessWaiter.waitFor(process, 5000));
    }
}
