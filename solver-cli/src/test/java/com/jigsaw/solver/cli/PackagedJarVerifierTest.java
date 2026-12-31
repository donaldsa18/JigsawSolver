package com.jigsaw.solver.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackagedJarVerifierTest {
    public static final class LoudOutput {
        public static void main(String[] args) {
            System.out.print("x".repeat(65536));
        }
    }

    @Test
    void consumesOutputLargerThanTheProcessPipe() throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        PackagedJarVerifier.smoke(java.toString(), "-cp", classpath, LoudOutput.class.getName());
    }

    @Test
    void drainsExpandedCliHelpBeforeWaitingForExit() throws IOException, InterruptedException {
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        PackagedJarVerifier.smoke(java.toString(), "-cp", System.getProperty("java.class.path"),
                JigsawSolverCli.class.getName(), "help");
    }

    @Test
    void rejectsEclipseCompilationErrorStub(@TempDir Path directory) throws IOException {
        Path jar = directory.resolve("broken.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "com.jigsaw.solver.cli.JigsawSolverCli");
        try (var output = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            output.putNextEntry(new JarEntry("com/jigsaw/solver/Broken.class"));
            output.write("Unresolved compilation problems:".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        IOException error = assertThrows(IOException.class, () -> PackagedJarVerifier.inspect(jar));
        assertTrue(error.getMessage().contains("Broken.class"));
    }
}
