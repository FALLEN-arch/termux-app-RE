package com.termux.app.features.sessions;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

@RunWith(RobolectricTestRunner.class)
public class SessionPersistenceTest {

    @Rule public TemporaryFolder mTemporaryFolder = new TemporaryFolder();

    @Test
    public void testSnapshotJsonRoundTrip() throws Exception {
        SessionSnapshot snapshot = new SessionSnapshot();
        snapshot.time = 1234;
        snapshot.currentHandle = "b2";
        SessionSnapshot.Session first = new SessionSnapshot.Session("a1");
        first.name = "build";
        first.workspaceId = "work";
        first.pinned = true;
        first.profileId = "p";
        first.workingDirectory = "/home/src";
        first.hasTranscript = true;
        snapshot.sessions.add(first);
        snapshot.sessions.add(new SessionSnapshot.Session("b2"));

        SessionSnapshot copy = SessionSnapshot.fromJson(snapshot.toJson());
        Assert.assertNotNull(copy);
        Assert.assertEquals(1234, copy.time);
        Assert.assertEquals("b2", copy.currentHandle);
        Assert.assertEquals(2, copy.sessions.size());
        SessionSnapshot.Session restored = copy.sessions.get(0);
        Assert.assertEquals("a1", restored.handle);
        Assert.assertEquals("build", restored.name);
        Assert.assertEquals("work", restored.workspaceId);
        Assert.assertTrue(restored.pinned);
        Assert.assertEquals("p", restored.profileId);
        Assert.assertEquals("/home/src", restored.workingDirectory);
        Assert.assertTrue(restored.hasTranscript);
        SessionSnapshot.Session second = copy.sessions.get(1);
        Assert.assertNull(second.name);
        Assert.assertNull(second.profileId);
        Assert.assertEquals(Workspace.DEFAULT_ID, second.workspaceId);
        Assert.assertFalse(second.hasTranscript);
    }

    @Test
    public void testInvalidSnapshots() {
        Assert.assertNull(SessionSnapshot.fromJson(null));
        Assert.assertNull(SessionSnapshot.fromJson("not json"));
        Assert.assertNull(SessionSnapshot.fromJson("{\"version\": 99, \"sessions\": []}"));
        // Handles name files, so other characters are not accepted.
        SessionSnapshot snapshot = SessionSnapshot.fromJson("{\"version\": 1, \"sessions\": [{\"handle\": \"../x\"}, {\"handle\": \"ok-1\"}]}");
        Assert.assertNotNull(snapshot);
        Assert.assertEquals(1, snapshot.sessions.size());
        Assert.assertEquals("ok-1", snapshot.sessions.get(0).handle);
    }

    @Test
    public void testCapTranscript() {
        Assert.assertEquals("", SessionPersistence.capTranscript(null, 10, 100));
        Assert.assertEquals("a\nb\nc", SessionPersistence.capTranscript("a\nb\nc\n\n  \n", 10, 100));
        Assert.assertEquals("b\nc", SessionPersistence.capTranscript("a\nb\nc", 2, 100));
        Assert.assertEquals("c", SessionPersistence.capTranscript("a\nb\nc", 1, 100));
        Assert.assertEquals("789", SessionPersistence.capTranscript("123456789", 10, 3));
        // A surrogate pair is not split.
        Assert.assertEquals("x", SessionPersistence.capTranscript("😀x", 10, 2));
    }

    @Test
    public void testFormatRestoredHistory() {
        String text = SessionPersistence.formatRestoredHistory("$ ls\n\u001b[31mred\u0007\tend", "Header", "Footer");
        Assert.assertEquals("\u001b[0;2mHeader\u001b[0m\r\n$ ls\r\n[31mred\tend\r\n\u001b[0;2mFooter\u001b[0m\r\n", text);
    }

    @Test
    public void testOlderQueuedSnapshotDoesNotReplaceSynchronousSnapshot() throws Exception {
        File directory = mTemporaryFolder.newFolder("sessions");
        CountDownLatch release = new CountDownLatch(1);
        try {
            // A slow write keeps the save thread busy while an older snapshot is queued.
            SessionPersistence.runOnSaveThread(() -> awaitQuietly(release), false);
            SessionPersistence.runOnSaveThread(() -> SessionPersistence.writeSnapshot(directory, snapshot("old"), transcripts("old")), false);

            // The final snapshot, like on Exit, waits a limited time behind the queued writes.
            Assert.assertFalse(SessionPersistence.runOnSaveThreadAndWait(() ->
                SessionPersistence.writeSnapshot(directory, snapshot("new"), transcripts("new")), 100));
        } finally {
            release.countDown();
        }
        // Even after the wait timed out, the final snapshot is written after the older one.
        Assert.assertTrue(SessionPersistence.runOnSaveThreadAndWait(() -> {}, 5000));
        assertSavedSnapshot(directory, "new");

        // Without a busy save thread, the synchronous save is written before it returns.
        SessionPersistence.runOnSaveThread(() -> SessionPersistence.writeSnapshot(directory, snapshot("old"), transcripts("old")), false);
        Assert.assertTrue(SessionPersistence.runOnSaveThreadAndWait(() ->
            SessionPersistence.writeSnapshot(directory, snapshot("final"), transcripts("final")), 5000));
        assertSavedSnapshot(directory, "final");
    }

    private static SessionSnapshot snapshot(String handle) {
        SessionSnapshot snapshot = new SessionSnapshot();
        SessionSnapshot.Session session = new SessionSnapshot.Session(handle);
        session.hasTranscript = true;
        snapshot.sessions.add(session);
        snapshot.currentHandle = handle;
        return snapshot;
    }

    private static Map<String, String> transcripts(String handle) {
        return Collections.singletonMap(handle, "history of " + handle);
    }

    /** Assert that the saved files are the ones of {@link #snapshot(String)} with {@code handle}. */
    private static void assertSavedSnapshot(File directory, String handle) throws IOException {
        SessionSnapshot saved = SessionSnapshot.fromJson(read(new File(directory, "sessions.json")));
        Assert.assertNotNull(saved);
        Assert.assertEquals(1, saved.sessions.size());
        Assert.assertEquals(handle, saved.sessions.get(0).handle);
        Assert.assertEquals(handle, saved.currentHandle);
        String[] files = directory.list();
        Assert.assertNotNull(files);
        Arrays.sort(files);
        Assert.assertArrayEquals(new String[]{"sessions.json", "transcript-" + handle + ".txt"}, files);
        Assert.assertEquals("history of " + handle, read(new File(directory, "transcript-" + handle + ".txt")));
    }

    private static String read(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int offset = 0;
            while (offset < bytes.length) {
                int read = in.read(bytes, offset, bytes.length - offset);
                if (read < 0) break;
                offset += read;
            }
            return new String(bytes, 0, offset, StandardCharsets.UTF_8);
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

}
