package com.mycompiler.compiler_backend;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Service
public class CodeExecutionService {

    private static final long TIMEOUT_SECONDS = 20;
    private static final int MAX_OUTPUT_BYTES = 10_000;
    private static final int MAX_FILES = 20;
    private static final int MAX_TOTAL_CHARS = 200_000;
    private static final int MAX_STDIN_CHARS = 10_000;

    private static final Pattern FILE_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,40}\\.(java|py)$");

    public RunResponse execute(String entry, List<RunRequest.SourceFile> files, String stdin) {
        // 1. Check the request
        if (entry == null || files == null || files.isEmpty()) {
            return new RunResponse("Nothing to run.", true);
        }
        if (files.size() > MAX_FILES) {
            return new RunResponse("Too many files (max " + MAX_FILES + ").", true);
        }
        int totalChars = 0;
        boolean entryFound = false;
        for (RunRequest.SourceFile f : files) {
            if (f.name() == null || f.content() == null || !FILE_NAME.matcher(f.name()).matches()) {
                return new RunResponse("Invalid file name: " + f.name(), true);
            }
            totalChars += f.content().length();
            if (f.name().equals(entry)) entryFound = true;
        }
        if (totalChars > MAX_TOTAL_CHARS) {
            return new RunResponse("The code is too large to run.", true);
        }
        if (!entryFound) {
            return new RunResponse("The file to run was not found.", true);
        }

        // The input the program will read (make sure the last line ends with a newline)
        String input = stdin == null ? "" : stdin;
        if (input.length() > MAX_STDIN_CHARS) {
            return new RunResponse("The input is too long (max " + MAX_STDIN_CHARS + " characters).", true);
        }
        if (!input.isEmpty() && !input.endsWith("\n")) {
            input += "\n";
        }

        // 2. Decide how to run it
        String image;
        List<String> runCommand;
        if (entry.endsWith(".java")) {
            String className = entry.substring(0, entry.length() - ".java".length());
            image = "eclipse-temurin:21-jdk";
            runCommand = List.of("sh", "-c", "javac -d /tmp/out *.java && java -cp /tmp/out " + className);
        } else {
            image = "python:3.12-slim";
            runCommand = List.of("python", "-B", entry);
        }

        Path dir = null;
        String containerName = "sandbox-" + UUID.randomUUID();
        try {
            dir = Files.createTempDirectory("run-");
            for (RunRequest.SourceFile f : files) {
                Files.writeString(dir.resolve(f.name()), f.content());
            }

            // 3. The same locked-down container, now with "-i" so it can receive input
            List<String> command = new ArrayList<>(List.of(
                    "docker", "run",
                    "--rm",
                    "-i",
                    "--name", containerName,
                    "--network", "none",
                    "--memory", "512m",
                    "--cpus", "1",
                    "--pids-limit", "64",
                    "--read-only",
                    "--tmpfs", "/tmp:rw,size=64m",
                    "--cap-drop", "ALL",
                    "--security-opt", "no-new-privileges",
                    "-v", dir.toAbsolutePath() + ":/app:ro",
                    "-w", "/app",
                    image
            ));
            command.addAll(runCommand);

            Path outputFile = dir.resolve("output.txt");
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .redirectOutput(outputFile.toFile())
                    .start();

            // Give the program its input, then close it (so the program sees "no more input")
            try (OutputStream toProgram = process.getOutputStream()) {
                toProgram.write(input.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // the program may already have finished without reading everything
            }

            boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                killContainer(containerName);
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