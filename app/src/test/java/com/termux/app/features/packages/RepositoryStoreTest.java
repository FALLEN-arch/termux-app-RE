package com.termux.app.features.packages;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class RepositoryStoreTest {

    @Rule
    public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void testLoadToggleAndBackup() throws Exception {
        File aptEtc = temporary.newFolder("apt");
        File source = new File(aptEtc, "sources.list");
        java.nio.file.Files.write(source.toPath(), ("# comment\n" +
            "deb https://example.com/apt stable main\n" +
            "# deb https://disabled.example.com stable main\n").getBytes(StandardCharsets.UTF_8));

        List<AptSourceEntry> sources = RepositoryStore.loadSources(aptEtc);
        Assert.assertEquals(2, sources.size());
        Assert.assertTrue(sources.get(0).enabled);
        Assert.assertFalse(sources.get(1).enabled);

        File backup = RepositoryStore.setEnabled(sources.get(0), false);
        Assert.assertTrue(backup.isFile());
        Assert.assertTrue(backup.getName().startsWith("sources.list.bak-"));
        // The backup keeps the file as it was before the change.
        Assert.assertEquals("deb https://example.com/apt stable main", read(backup).split("\n")[1]);
        Assert.assertEquals("# deb https://example.com/apt stable main", read(source).split("\n")[1]);

        sources = RepositoryStore.loadSources(aptEtc);
        RepositoryStore.remove(sources.get(0));
        Assert.assertFalse(read(source).contains("example.com/apt"));
    }

    @Test
    public void testEditsRefuseAChangedFile() throws Exception {
        File aptEtc = temporary.newFolder("apt");
        File source = new File(aptEtc, "sources.list");
        java.nio.file.Files.write(source.toPath(), ("deb https://a.example.com/apt stable main\n" +
            "deb https://b.example.com/apt stable main\n").getBytes(StandardCharsets.UTF_8));
        List<AptSourceEntry> sources = RepositoryStore.loadSources(aptEtc);
        // Edited elsewhere while the screen was open: the remembered line now holds another source.
        java.nio.file.Files.write(source.toPath(), ("deb https://b.example.com/apt stable main\n" +
            "deb https://a.example.com/apt stable main\n").getBytes(StandardCharsets.UTF_8));
        assertChanged(() -> RepositoryStore.remove(sources.get(0)));
        assertChanged(() -> RepositoryStore.setEnabled(sources.get(1), false));
        // The same source, but disabled meanwhile.
        java.nio.file.Files.write(source.toPath(), ("# deb https://a.example.com/apt stable main\n" +
            "deb https://b.example.com/apt stable main\n").getBytes(StandardCharsets.UTF_8));
        assertChanged(() -> RepositoryStore.remove(sources.get(0)));
        // Lines removed.
        java.nio.file.Files.write(source.toPath(), "\n".getBytes(StandardCharsets.UTF_8));
        assertChanged(() -> RepositoryStore.remove(sources.get(1)));
        Assert.assertEquals("\n", read(source));
        File[] backups = aptEtc.listFiles((dir, name) -> name.contains(".bak-"));
        Assert.assertNotNull(backups);
        Assert.assertEquals(0, backups.length);
    }

    @Test
    public void testChosenMirrorsLinkToGroupCanBeReplaced() {
        // A link to a mirror group directory, as termux-change-repo makes it, or a dangling link.
        Assert.assertNull(RepositoryStore.chosenMirrorsProblem(true, true, true));
        Assert.assertNull(RepositoryStore.chosenMirrorsProblem(true, false, false));
        Assert.assertNull(RepositoryStore.chosenMirrorsProblem(false, false, false));
        Assert.assertNotNull(RepositoryStore.chosenMirrorsProblem(false, true, true));
        Assert.assertNotNull(RepositoryStore.chosenMirrorsProblem(false, false, true));
    }

    private interface Edit {
        void run() throws Exception;
    }

    private static void assertChanged(Edit edit) throws Exception {
        try {
            edit.run();
            Assert.fail("Edited a file that changed since it was loaded");
        } catch (RepositoryStore.SourceChangedException expected) {
            // The file is left as it is.
        }
    }

    @Test
    public void testAddRepository() throws Exception {
        File aptEtc = temporary.newFolder("apt");
        RepositoryStore.add(aptEtc, "https://example.com/apt", "stable", "main extra");
        List<AptSourceEntry> sources = RepositoryStore.loadSources(aptEtc);
        Assert.assertEquals(1, sources.size());
        Assert.assertEquals("deb https://example.com/apt stable main extra", sources.get(0).declaration);
    }

    private static String read(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

}
