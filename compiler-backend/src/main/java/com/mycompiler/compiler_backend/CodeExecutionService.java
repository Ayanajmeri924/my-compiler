package com.mycompiler.compiler_backend;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Service
public class CodeExecutionService {

    private static final int MAX_FILES = 20;
    private static final int MAX_TOTAL_CHARS = 200_000;
    private static final int MAX_CONCURRENT_RUNS = 3;      // protects your laptop
    private static final long PENDING_TTL_MS = 60_000;     // a prepared run must be started within 60s

    private static final Pattern FILE_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,40}\\.(java|py)$");

    // Everything needed to start a run. roomId and runner are null when someone runs code alone.
    public record PreparedRun(Path dir, List<String> command, String containerName, long createdAt,
                              String roomId, String runner, String entry) {}

    private final Map<String, PreparedRun> pending = new ConcurrentHashMap<>();
    private final AtomicInteger activeRuns = new AtomicInteger();

    public StartResponse prepare(String entry, List<RunRequest.SourceFile> files, String roomId, String runner) {
        purgeStale();

        // 1. Check the request
        if (entry == null || files == null || files.isEmpty()) {
            return new StartResponse(null, "Nothing to run.");
        }
        if (files.size() > MAX_FILES) {
            return new StartResponse(null, "Too many files (max " + MAX_FILES + ").");
        }
        int totalChars = 0;
        boolean entryFound = false;
        for (RunRequest.SourceFile f : files) {
            if (f.name() == null || f.content() == null || !FILE_NAME.matcher(f.name()).matches()) {
                return new StartResponse(null, "Invalid file name: " + f.name());
            }
            totalChars += f.content().length();
            if (f.name().equals(entry)) entryFound = true;
        }
        if (totalChars > MAX_TOTAL_CHARS) {
            return new StartResponse(null, "The code is too large to run.");
        }
        if (!entryFound) {
            return new StartResponse(null, "The file to run was not found.");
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
            // -u: print immediately (otherwise Python holds prompts back), -B: no .pyc files
            runCommand = List.of("python", "-u", "-B", entry);
        }

        Path dir = null;
        try {
            dir = Files.createTempDirectory("run-");
            for (RunRequest.SourceFile f : files) {
                Files.writeString(dir.resolve(f.name()), f.content());
            }

            String containerName = "sandbox-" + UUID.randomUUID();
            List<String> command = new ArrayList<>(List.of(
                    "docker", "run",
                    "--rm",
                    "-i",                                    // keep input open so we can type to the program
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

            String runId = UUID.randomUUID().toString();
            pending.put(runId, new PreparedRun(dir, command, containerName, System.currentTimeMillis(),
                    roomId, runner, entry));
            return new StartResponse(runId, null);

        } catch (IOException e) {
            deleteQuietly(dir);
            return new StartResponse(null, "Server error: " + e.getMessage());
        }
    }

    // The WebSocket handler collects a prepared run (each run id works only once)
    public PreparedRun take(String runId) {
        return pending.remove(runId);
    }

    // Allow at most MAX_CONCURRENT_RUNS programs at the same time
    public boolean acquireSlot() {
        while (true) {
            int current = activeRuns.get();
            if (current >= MAX_CONCURRENT_RUNS) return false;
            if (activeRuns.compareAndSet(current, current + 1)) return true;
        }
    }

    // A run is over: delete its folder and free its slot
    public void finish(PreparedRun run) {
        deleteQuietly(run.dir());
        activeRuns.decrementAndGet();
    }

    // A run that never started: delete its folder only
    public void discard(PreparedRun run) {
        deleteQuietly(run.dir());
    }

    public void killContainer(String name) {
        try {
            new ProcessBuilder("docker", "rm", "-f", name).start().waitFor(5, TimeUnit.SECONDS);
        } catch (Exception ignored) {}
    }

    // Prepared runs that nobody started are cleaned up
    private void purgeStale() {
        long now = System.currentTimeMillis();
        pending.entrySet().removeIf(entry -> {
            if (now - entry.getValue().createdAt() > PENDING_TTL_MS) {
                deleteQuietly(entry.getValue().dir());
                return true;
            }
            return false;
        });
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