package com.mycompiler.compiler_backend;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

@Service
public class CodeExecutionService {

    private static final long TIMEOUT_SECONDS = 10;

    public RunResponse execute(String language, String code) {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("run-");

            List<String> command;
            switch (language) {
                case "java" -> {
                    Files.writeString(dir.resolve("Main.java"), code);
                    command = List.of("java", "Main.java");
                }
                case "python" -> {
                    Files.writeString(dir.resolve("main.py"), code);
                    command = List.of("python", "main.py");
                }
                default -> {
                    return new RunResponse("Unsupported language: " + language, true);
                }
            }

            Path outputFile = dir.resolve("output.txt");
            Process process = new ProcessBuilder(command)
                    .directory(dir.toFile())
                    .redirectErrorStream(true)
                    .redirectOutput(outputFile.toFile())
                    .start();

            boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new RunResponse("Time limit exceeded (" + TIMEOUT_SECONDS + "s).", true);
            }

            String output = Files.readString(outputFile);
            return new RunResponse(output, process.exitValue() != 0);

        } catch (Exception e) {
            return new RunResponse("Server error: " + e.getMessage(), true);
        } finally {
            deleteQuietly(dir);
        }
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