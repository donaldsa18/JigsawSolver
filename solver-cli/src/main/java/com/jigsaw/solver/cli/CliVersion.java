package com.jigsaw.solver.cli;

import java.io.IOException;
import java.util.Properties;
import java.util.regex.Pattern;

final class CliVersion {
    private static final String BUILD_INFO_RESOURCE = "/com/jigsaw/solver/image/internal/run/build-info.properties";
    private static final Pattern GIT_DESCRIBE_VERSION = Pattern.compile(
            "v\\d+\\.\\d+\\.\\d+(?:-\\d+-g[0-9a-fA-F]{7,40})?(?:-dirty)?");

    private CliVersion() {
    }

    static String current() throws IOException {
        Properties properties = new Properties();
        try (var input = CliVersion.class.getResourceAsStream(BUILD_INFO_RESOURCE)) {
            if (input == null) {
                throw new IOException("Git version metadata is missing; rebuild the CLI from a Git checkout.");
            }
            properties.load(input);
        }
        String version = properties.getProperty("gitVersion", "");
        if (!GIT_DESCRIBE_VERSION.matcher(version).matches()) {
            throw new IOException(
                    "Git version metadata is invalid; build from a checkout with a reachable vMAJOR.MINOR.PATCH tag.");
        }
        return version;
    }
}
