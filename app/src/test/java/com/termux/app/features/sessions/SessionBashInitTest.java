package com.termux.app.features.sessions;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Runs the bash init script with the bash of the computer the tests run on, like a session started
 * with startup automation: a login shell started with the environment of {@link SessionLaunchPlan},
 * with a profile like the one of Termux. Skipped if bash 5.1 or later is not installed.
 */
public class SessionBashInitTest {

    @Rule public TemporaryFolder mTemporaryFolder = new TemporaryFolder();

    private File mHome;
    private File mLog;
    private File mInit;
    private File mStartup;

    @Before
    public void setUp() throws Exception {
        Assume.assumeTrue("bash 5.1 or later is not installed", isBash51OrLaterInstalled());
        File root = mTemporaryFolder.getRoot();
        File prefix = new File(root, "usr");
        mHome = new File(root, "home");
        Assert.assertTrue(new File(prefix, "etc").mkdirs() && mHome.mkdirs());
        mLog = new File(root, "log");

        // Like the profile of Termux, which sources bash.bashrc and ~/.bashrc for interactive login shells.
        write(new File(prefix, "etc/profile"), "echo profile >> \"$LOG\"\n" +
            "if [ -n \"${BASH:-}\" ] && [ -n \"${PS1:-}\" ] && [ -z \"${POSIXLY_CORRECT:-}\" ]; then\n" +
            "    . '" + prefix + "/etc/bash.bashrc'\n" +
            "    if shopt -q login_shell && [ -f ~/.bashrc ]; then . ~/.bashrc; fi\n" +
            "fi\n");
        write(new File(prefix, "etc/bash.bashrc"), "echo bash.bashrc >> \"$LOG\"\n");
        write(new File(mHome, ".bash_profile"), "echo bash_profile >> \"$LOG\"\n");
        mStartup = new File(root, "startup.sh");
        write(mStartup, "echo \"startup posix=$(shopt -qo posix && echo on || echo off)\" >> \"$LOG\"\n");

        mInit = new File(root, "init.bash");
        write(mInit, SessionStartup.expandShellFile(read(new File("src/main/res/raw/feature_sessions_init_bash")),
            root.getPath(), prefix.getPath()));
    }

    @Test
    public void testPromptCommandOfUserDoesNotRemoveSetup() throws Exception {
        write(new File(mHome, ".bashrc"), "echo bashrc >> \"$LOG\"\nPROMPT_COMMAND='history -a'\n");

        String output = runSession(
            "echo \"login=$(shopt -q login_shell && echo yes || echo no)" +
                " posix=$(shopt -qo posix && echo on || echo off)" +
                " inherit_errexit=$(shopt -q inherit_errexit && echo on || echo off)" +
                " exported=$(env | grep -c -E '^(ENV|SHELLOPTS|TERMUX_RE_STARTUP|TERMUX_RE_NOTIFY_AFTER)=')" +
                " history=${HISTFILE#$HOME/}\"\n" +
            "echo \"prompt_command=${PROMPT_COMMAND//$'\\n'/;}\"\n" +
            "true\n" +
            "false\n");

        // The startup files are sourced like for a login shell, then the startup commands.
        Assert.assertEquals("profile\nbash.bashrc\nbashrc\nbash_profile\nstartup posix=off\n", read(mLog));
        // The shell is the login shell it would be without the setup.
        assertContains(output, "login=yes posix=off inherit_errexit=off exported=0 history=.bash_history\n");
        // The notifications are set up and the PROMPT_COMMAND of the user is kept.
        assertContains(output, "prompt_command=__termux_re_precmd;history -a\n");
        assertContains(output, "\033]777;notify;Command finished;true · 0s\007");
        assertContains(output, "\033]777;notify;Command failed (exit 1);false · 0s\007");
    }

    @Test
    public void testPromptCommandArrayOfUserIsKept() throws Exception {
        write(new File(mHome, ".bashrc"), "PROMPT_COMMAND=('history -a' 'echo second > /dev/null')\n");

        String output = runSession("echo \"count=${#PROMPT_COMMAND[@]} first=${PROMPT_COMMAND[0]//$'\\n'/;} second=${PROMPT_COMMAND[1]}\"\n");

        assertContains(output, "count=2 first=__termux_re_precmd;history -a second=echo second > /dev/null\n");
    }

    /** Run {@code commands} in a session and get what it wrote to stdout. */
    private String runSession(String commands) throws Exception {
        File stdout = new File(mTemporaryFolder.getRoot(), "stdout");
        ProcessBuilder builder = new ProcessBuilder("bash", "-l", "-i").directory(mHome)
            .redirectOutput(stdout).redirectError(new File(mTemporaryFolder.getRoot(), "stderr"));
        Map<String, String> environment = builder.environment();
        String path = environment.get("PATH");
        environment.clear();
        environment.put("PATH", path != null ? path : "/usr/bin:/bin");
        environment.put("HOME", mHome.getPath());
        environment.put("TERM", "dumb");
        environment.put("LOG", mLog.getPath());
        environment.putAll(SessionLaunchPlan.create(new SessionLaunchPlan.Paths("/unused", mInit.getParent()),
            "/bin/bash", true, Collections.singletonList(mStartup.getPath()), 1, null).environment);
        // Notify about all commands.
        environment.put(SessionLaunchPlan.ENV_NOTIFY_AFTER, "0");

        Process process = builder.start();
        try (OutputStream in = process.getOutputStream()) {
            in.write((commands + "exit\n").getBytes(StandardCharsets.UTF_8));
        }
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroy();
            Assert.fail("bash did not exit");
        }
        return read(stdout);
    }

    private static boolean isBash51OrLaterInstalled() {
        try {
            Process process = new ProcessBuilder("bash", "-c", "echo $((BASH_VERSINFO[0] * 100 + BASH_VERSINFO[1]))")
                .redirectErrorStream(true).start();
            String version;
            try (InputStream in = process.getInputStream()) {
                version = readFully(in).trim();
            }
            return process.waitFor(10, TimeUnit.SECONDS) && Integer.parseInt(version) >= 501;
        } catch (IOException | NumberFormatException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void assertContains(String text, String expected) {
        Assert.assertTrue("Expected \"" + expected + "\" in:\n" + text, text.contains(expected));
    }

    private static void write(File file, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String read(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return readFully(in);
        }
    }

    private static String readFully(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

}
