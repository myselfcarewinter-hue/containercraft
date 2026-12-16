package com.containercraft.testapps;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Builds a command line that runs {@link TestApp} with the same JVM that runs the tests. */
public final class JavaCommand {

    private JavaCommand() {
    }

    public static List<String> of(String... appArgs) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath;
        try {
            // The directory (or jar) that contains TestApp.class, e.g. target/test-classes.
            classpath = Path.of(TestApp.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString();
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
        List<String> cmd = new ArrayList<>(List.of(java, "-cp", classpath, TestApp.class.getName()));
        cmd.addAll(List.of(appArgs));
        return cmd;
    }
}
