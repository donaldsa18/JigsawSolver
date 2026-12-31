package com.jigsaw.solver.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

import org.opencv.core.Core;

import com.jigsaw.solver.image.OpenCvRuntime;
import com.jigsaw.solver.image.SolveRenderer;

/** Checks the actual shaded artifact, including Eclipse compiler error stubs. */
public final class PackagedJarVerifier {
    private PackagedJarVerifier() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length == 1 && args[0].equals("--runtime-smoke")) {
            if (ServiceLoader.load(SolveRenderer.class).findFirst().isEmpty()) {
                throw new IOException("Packaged solve renderer is missing.");
            }
            OpenCvRuntime runtime = ServiceLoader.load(OpenCvRuntime.class).findFirst()
                    .orElseThrow(() -> new IOException("Packaged OpenCV runtime is missing."));
            runtime.load();
            if (Core.getBuildInformation().isBlank()) {
                throw new IOException("Packaged OpenCV runtime returned no build information.");
            }
            return;
        }
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected the packaged CLI JAR path.");
        }
        Path jar = Path.of(args[0]).toAbsolutePath();
        inspect(jar);
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        smoke(java.toString(), "-jar", jar.toString(), "help");
        smoke(java.toString(), "-cp", jar.toString(), PackagedJarVerifier.class.getName(), "--runtime-smoke");
    }

    static void smoke(String... command) throws IOException, InterruptedException {
        Path outputFile = Files.createTempFile("jigsaw-cli-smoke-", ".log");
        Process process = null;
        try {
            process = new ProcessBuilder(command)
                    .redirectErrorStream(true).redirectOutput(outputFile.toFile()).start();
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor();
                throw new IOException("Packaged CLI smoke test timed out.");
            }
            String output = Files.readString(outputFile, StandardCharsets.UTF_8);
            if (process.exitValue() != 0 || (command[1].equals("-jar") && !output.contains("Usage:"))) {
                throw new IOException("Packaged CLI smoke test failed: " + output);
            }
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            Files.deleteIfExists(outputFile);
        }
    }

    static void inspect(Path path) throws IOException {
        try (JarFile jar = new JarFile(path.toFile())) {
            if (jar.getManifest() == null || !"com.jigsaw.solver.cli.JigsawSolverCli".equals(
                    jar.getManifest().getMainAttributes().getValue("Main-Class"))) {
                throw new IOException("Packaged CLI has a missing or invalid main class: " + path);
            }
            int classes = 0;
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!entry.getName().startsWith("com/jigsaw/solver/") || !entry.getName().endsWith(".class")) {
                    continue;
                }
                classes++;
                try (var input = jar.getInputStream(entry)) {
                    String contents = new String(input.readAllBytes(), StandardCharsets.ISO_8859_1);
                    if (contents.contains(String.join(" ", "Unresolved", "compilation", "problem"))) {
                        throw new IOException("Packaged class contains an Eclipse compilation error: "
                                + entry.getName());
                    }
                }
            }
            if (classes == 0) {
                throw new IOException("Packaged CLI contains no solver classes: " + path);
            }
        }
    }
}
