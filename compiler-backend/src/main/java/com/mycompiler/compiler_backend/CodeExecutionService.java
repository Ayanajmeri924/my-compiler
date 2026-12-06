package com.mycompiler.compiler_backend;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

@Service
public class CodeExecutionService {

    private static final long TIMEOUT_SECONDS = 15;     // Java needs a moment to start in Docker
    private static final int MAX_OUTPUT_BYTES = 10_000; // cut off huge outputs

    public RunResponse execute(String language, String code) {
        Path dir = null;
        String containerName = "sandbox-" + UUID.randomUUID();
        try {
            dir = Files.createTempDirectory("run-");

            String image;
            String fileName;
            List<String> runCommand;
            switch (language) {
                case "java" -> {
                    image = "eclipse-temurin:21-jdk";
                    fileName = "Main.java";
                    runCommand = List.of("java", "Main.java");
                }
                case "python" -> {
                    image = "python:3.12-slim";
                    fileName = "main.py";
                    runCommand = List.of("python", "main.py");
                }
                default -> {
                    return new RunResponse("Unsupported language: " + language, true);
                }
            }

            Files.writeString(dir.resolve(fileName), code);

            // The locked-down container
            List<String> command = new ArrayList<>(List.of(
                    "docker", "run",
                    "--rm",                                  // delete container when done
                    "--name", containerName,
                    "--network", "none",                     // no internet
                    "--memory", "512m",                      // memory limit
                    "--cpus", "1",                           // CPU limit
                    "--pids-limit", "64",                    // stops fork bombs
                    "--read-only",                           // container filesystem is read-only
                    "--tmpfs", "/tmp:rw,size=64m",           // small writable scratch space
                    "--cap-drop", "ALL",                     // remove extra Linux privileges
                    "--security-opt", "no-new-privileges",
                    "-v", dir.toAbsolutePath() + ":/app:ro", // only this folder, read-only
                    "-w", "/app",
                    image
            ));
            command.addAll(runCommand);

            Path outputFile = dir.resolve("output.txt");
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(outputFile.toFile())
                    .start();

            boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                killContainer(containerName);   // make sure the container really stops
                return new RunResponse("Time limit exceeded (" + TIMEOUT_SECONDS + "s).", true);
            }

            String output = readLimited(outputFile);
            return new RunResponse(output, process.exitValue() != 0);

        } catch (Exception e) {
            return new RunResponse("Server error: " + e.getMessage(), true);
        } finally {
            deleteQuietly(dir);
        }
    }

    private String readLimited(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] bytes = in.readNBytes(MAX_OUTPUT_BYTES + 1);
            if (bytes.length > MAX_OUTPUT_BYTES) {
                return new String(bytes, 0, MAX_OUTPUT_BYTES) + "\n... output truncated";
            }
            return new String(bytes);
        }
    }

    private void killContainer(String name) {
        try {
            new ProcessBuilder("docker", "rm", "-f", name).start().waitFor(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {}
    }

    private void deleteQuietly(Path dir) {
        if (dir == null) return;
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }
}