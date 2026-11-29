package com.termux.app.features.packages;

import org.junit.Test;
import java.io.File;
import static org.junit.Assert.assertEquals;

public class OfficialWrapperTest {
    @Test public void rewritesBinaryMetadataAndLinksWithoutChangingDownload() throws Exception {
        assertEquals(0, fixture("wrapper-test.sh", "dpkg"));
    }

    @Test public void officialCommandDisablesRecursiveInstallsAndRestoresState() throws Exception {
        assertEquals(0, fixture("official-command-test.sh", "termux-re-official"));
    }

    /** Runs a fixture script from the test resources against the asset it tests. */
    private static int fixture(String script, String asset) throws Exception {
        File project = new File(System.getProperty("user.dir"));
        if (!new File(project, "src/main/assets").isDirectory()) project = new File(project, "app");
        Process process = new ProcessBuilder("bash",
            new File(project, "src/test/resources/termux-re-compat/" + script).getAbsolutePath(),
            new File(project, "src/main/assets/termux-re-compat/" + asset).getAbsolutePath())
            .inheritIO().start();
        return process.waitFor();
    }
}
