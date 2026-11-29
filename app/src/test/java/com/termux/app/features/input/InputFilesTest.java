package com.termux.app.features.input;

import static org.junit.Assert.*;

import com.termux.shared.termux.settings.properties.TermuxPropertyConstants;

import org.junit.Test;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.Properties;

public class InputFilesTest {
    @Test
    public void fuzzyMatchingAllowsGapsAndPrefersContiguousMatches() {
        assertTrue(InputFiles.score("New session", "ns") >= 0);
        assertTrue(
                InputFiles.score("next session", "next")
                        > InputFiles.score("new extra terminal", "next"));
        assertEquals(-1, InputFiles.score("Settings", "xyz"));
        assertEquals(InputFiles.score("SETTINGS", "SET"), InputFiles.score("settings", "set"));
    }

    @Test
    public void propertyUpdatePreservesCommentsAndContinuationOfOtherProperties() throws Exception {
        String original =
                "# Keep this\r\n"
                    + "extra-keys = [['ESC'],\\\r\n"
                    + " ['TAB']]\r\n"
                    + "# extra-keys = disabled\r\n"
                    + "other=hello\\\n"
                    + " world\n"
                    + "extra-keys-style: all\n";
        String json = "[[{\"key\":\"a\\nb\\\\c\"}]]";
        String result = InputFiles.keyboardProperties(original, json, "none");
        assertTrue(result.contains("# Keep this\r\n"));
        assertTrue(result.contains("other=hello\\\n world\n"));
        assertTrue(result.contains("# extra-keys = disabled"));
        assertFalse(result.contains(" ['TAB']]"));
        Properties properties = new Properties();
        properties.load(new StringReader(result));
        assertEquals(json, properties.getProperty("extra-keys"));
        assertEquals("none", properties.getProperty("extra-keys-style"));
    }

    @Test
    public void bashDeletionIncludesTimestampAndOnlySelectedDuplicate() {
        String history = "#123\necho hello\n#124\necho hello\n";
        List<InputFiles.Entry> entries = InputFiles.history(history, "bash");
        assertEquals(2, entries.size());
        assertEquals("#124\necho hello\n", InputFiles.deleteHistory(history, entries.get(0)));
    }

    @Test
    public void zshExtendedHistoryAndFishMetadata() {
        assertEquals(
                "echo hello", InputFiles.history(": 123:0;echo hello\n", "zsh").get(0).command);
        String fish =
                "- cmd: echo one\\n"
                    + "echo two\n"
                    + "  when: 123\n"
                    + "  paths:\n"
                    + "    - /tmp\n"
                    + "- cmd: pwd\n"
                    + "  when: 124\n";
        List<InputFiles.Entry> entries = InputFiles.history(fish, "fish");
        assertEquals(2, entries.size());
        assertEquals("echo one\necho two", entries.get(0).command);
        assertEquals("- cmd: pwd\n  when: 124\n", InputFiles.deleteHistory(fish, entries.get(0)));
    }

    @Test
    public void multilineHistoryStaysOneCommand() {
        String bash = "#123\nfor i in a b; do\n echo $i\ndone\n#124\npwd\n";
        List<InputFiles.Entry> entries = InputFiles.history(bash, "bash");
        assertEquals(2, entries.size());
        assertEquals("for i in a b; do\n echo $i\ndone", entries.get(0).command);
        assertEquals("#124\npwd\n", InputFiles.deleteHistory(bash, entries.get(0)));
        assertEquals(
                "echo one\necho two",
                InputFiles.history(": 123:0;echo one\\\necho two\n", "zsh").get(0).command);
    }

    @Test
    public void fishLiteralBackslashNIsNotDecodedAsNewline() {
        assertEquals(
                "echo \\n",
                InputFiles.history("- cmd: echo \\\\n\n  when: 1\n", "fish").get(0).command);
    }

    /** Write {@code text} like zsh does: bytes it uses internally become Meta (0x83), byte ^ 32. */
    private static byte[] zshMetafy(String text) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if (c == 0 || (c >= 0x83 && c <= 0xa2)) {
                out.write(0x83);
                out.write(c ^ 32);
            } else out.write(c);
        }
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part, 0, part.length);
        return out.toByteArray();
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    public void zshCommandsAreUnmetafiedAndDecodedAsUtf8() {
        String raw =
                new String(
                        concat(ascii(": 1:0;echo "), zshMetafy("→ ß 日本"), ascii("\n")),
                        StandardCharsets.ISO_8859_1);
        List<InputFiles.Entry> entries = InputFiles.history(raw, "zsh");
        assertEquals(1, entries.size());
        assertEquals("echo → ß 日本", entries.get(0).command);
        assertEquals(raw.length(), entries.get(0).end);
        // Without metafication, like in bash history, a 0x83 byte stays as it is.
        assertEquals("a\ufffdb", InputFiles.decodeCommand("a\u0083b", false));
    }

    @Test
    public void deletingHistoryKeepsAllOtherBytes() throws Exception {
        Path dir = Files.createTempDirectory("input-history-test");
        java.io.File zsh = dir.resolve(".zsh_history").toFile();
        java.io.File bash = dir.resolve(".bash_history").toFile();
        try {
            byte[] zshKept = concat(ascii(": 1:0;echo "), zshMetafy("→ ß"), ascii("\n"));
            byte[] zshOriginal = concat(zshKept, ascii(": 2:0;echo "), zshMetafy("日本"), ascii("\n"));
            Files.write(zsh.toPath(), zshOriginal);
            String text = InputFiles.readRaw(zsh);
            List<InputFiles.Entry> entries = InputFiles.history(text, "zsh");
            assertEquals("echo 日本", entries.get(1).command);
            InputFiles.replaceRaw(zsh, InputFiles.deleteHistory(text, entries.get(1)), true);
            assertArrayEquals(zshKept, Files.readAllBytes(zsh.toPath()));
            assertArrayEquals(zshOriginal, Files.readAllBytes(dir.resolve(".zsh_history.bak")));

            // Latin-1 bytes, which are not valid UTF-8, in another entry of bash history.
            byte[] bashKept = concat(ascii("#1\necho caf"), new byte[] {(byte) 0xe9}, ascii("\n"));
            Files.write(bash.toPath(), concat(bashKept, ascii("#2\necho two\n")));
            text = InputFiles.readRaw(bash);
            entries = InputFiles.history(text, "bash");
            assertEquals(2, entries.size());
            assertEquals("echo caf\ufffd", entries.get(0).command);
            assertEquals("echo two", entries.get(1).command);
            InputFiles.replaceRaw(bash, InputFiles.deleteHistory(text, entries.get(1)), false);
            assertArrayEquals(bashKept, Files.readAllBytes(bash.toPath()));
        } finally {
            Files.deleteIfExists(zsh.toPath());
            Files.deleteIfExists(dir.resolve(".zsh_history.bak"));
            Files.deleteIfExists(bash.toPath());
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void keyboardLayoutUsesTheAppDefaultsForUnsetOrEmptyValues() throws Exception {
        String[] defaults = {
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS,
            TermuxPropertyConstants.DEFAULT_IVALUE_EXTRA_KEYS_STYLE
        };
        assertArrayEquals(defaults, InputFiles.keyboardLayout(""));
        assertArrayEquals(defaults, InputFiles.keyboardLayout("# none\nextra-keys =\nextra-keys-style=\n"));
        assertArrayEquals(
                new String[] {"[['A']]", "all"},
                InputFiles.keyboardLayout("extra-keys = [['A']]\nextra-keys-style: all\n"));
    }

    @Test
    public void atomicReplaceMakesBackup() throws Exception {
        Path dir = Files.createTempDirectory("input-test");
        java.io.File file = dir.resolve("termux.properties").toFile();
        try {
            InputFiles.replace(file, "original", true);
            InputFiles.replace(file, "updated", true);
            assertEquals("original", InputFiles.read(dir.resolve("termux.properties.bak").toFile()));
            assertEquals("updated", InputFiles.read(file));
            assertEquals("", InputFiles.read(dir.resolve("missing").toFile()));
            // Only the file and its backup are left, no temporary files.
            assertEquals(2, dir.toFile().list().length);
        } finally {
            Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(dir.resolve("termux.properties.bak"));
            Files.deleteIfExists(dir);
        }
    }
}
