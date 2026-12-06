package com.mycompiler.compiler_backend;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class RunSocketHandler extends TextWebSocketHandler {

    private static final int MAX_RUN_SECONDS = 120;       // a run can last at most 2 minutes
    private static final int MAX_OUTPUT_CHARS = 100_000;  // stops programs that print forever
    private static final int MAX_INPUT_CHARS = 10_000;

    private final CodeExecutionService executionService;

    // websocket session id -> the program running for that connection
    private final Map<String, LiveRun> liveRuns = new ConcurrentHashMap<>();

    private static class LiveRun {
        final Process process;
        final OutputStream stdin;                       // what we type goes in here
        final CodeExecutionService.PreparedRun run;
        final AtomicInteger inputChars = new AtomicInteger();
        final AtomicBoolean cleanedUp = new AtomicBoolean();

        LiveRun(Process process, CodeExecutionService.PreparedRun run) {
            this.process = process;
            this.stdin = process.getOutputStream();
            this.run = run;
        }
    }

    public RunSocketHandler(CodeExecutionService executionService) {
        this.executionService = executionService;
    }

    // The browser connects: ws://localhost:8080/run-ws?id=<run id>
    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String runId = param(session, "id");
        CodeExecutionService.PreparedRun run = runId == null ? null : executionService.take(runId);

        if (run == null) {
            send(session, "out|This run has expired. Press Run again.\n");
            session.close();
            return;
        }
        if (!executionService.acquireSlot()) {
            executionService.discard(run);
            send(session, "out|Too many programs are running right now. Try again in a moment.\n");
            session.close();
            return;
        }

        Process process;
        try {
            process = new ProcessBuilder(run.command()).redirectErrorStream(true).start();
        } catch (IOException e) {
            executionService.finish(run);
            send(session, "out|Could not start Docker: " + e.getMessage() + "\n");
            session.close();
            return;
        }

        LiveRun live = new LiveRun(process, run);
        liveRuns.put(session.getId(), live);
        startOutputPump(session, live);
        startWatchdog(session, live);
    }

    // The browser sends:  in|<one line>   eof|   stop|
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        LiveRun live = liveRuns.get(session.getId());
        if (live == null) return;

        String[] parts = message.getPayload().split("\\|", 2);
        String type = parts[0];
        String payload = parts.length > 1 ? parts[1] : "";

        switch (type) {
            case "in" -> {
                if (live.inputChars.addAndGet(payload.length() + 1) > MAX_INPUT_CHARS) return;
                try {
                    live.stdin.write((payload + "\n").getBytes(StandardCharsets.UTF_8));
                    live.stdin.flush();
                } catch (IOException ignored) {
                    // the program has already finished
                }
            }
            case "eof" -> {
                try { live.stdin.close(); } catch (IOException ignored) { }
            }
            case "stop" -> {
                send(session, "out|\n[Stopped]\n");
                kill(live);
            }
            default -> { }
        }
    }

    // The browser left (closed the tab, or started a new run): stop the program
    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        LiveRun live = liveRuns.get(session.getId());
        if (live != null) kill(live);
    }

    // Reads everything the program prints and forwards it to the browser straight away
    private void startOutputPump(WebSocketSession session, LiveRun live) {
        Thread pump = new Thread(() -> {
            int total = 0;
            try (Reader reader = new InputStreamReader(live.process.getInputStream(), StandardCharsets.UTF_8)) {
                char[] buffer = new char[1024];
                int n;
                while ((n = reader.read(buffer)) != -1) {
                    total += n;
                    if (total > MAX_OUTPUT_CHARS) {
                        send(session, "out|\n[Too much output, the program was stopped]\n");
                        kill(live);
                        break;
                    }
                    send(session, "out|" + new String(buffer, 0, n));
                }
            } catch (IOException ignored) { }

            int exitCode = -1;
            try {
                exitCode = live.process.waitFor();
            } catch (InterruptedException ignored) { }

            send(session, "exit|" + exitCode);
            cleanup(session, live);
            closeQuietly(session);
        });
        pump.setDaemon(true);
        pump.start();
    }

    // Stops runs that last too long
    private void startWatchdog(WebSocketSession session, LiveRun live) {
        Thread watchdog = new Thread(() -> {
            try {
                if (!live.process.waitFor(MAX_RUN_SECONDS, TimeUnit.SECONDS)) {
                    send(session, "out|\n[Stopped: a run can last at most " + MAX_RUN_SECONDS + " seconds]\n");
                    kill(live);
                }
            } catch (InterruptedException ignored) { }
        });
        watchdog.setDaemon(true);
        watchdog.start();
    }

    // Killing the docker command is not enough, the container itself must be removed too
    private void kill(LiveRun live) {
        live.process.destroyForcibly();
        executionService.killContainer(live.run.containerName());
    }

    private void cleanup(WebSocketSession session, LiveRun live) {
        liveRuns.remove(session.getId());
        if (live.cleanedUp.compareAndSet(false, true)) {
            executionService.finish(live.run);
        }
    }

    private void send(WebSocketSession session, String text) {
        if (!session.isOpen()) return;
        try {
            synchronized (session) {
                session.sendMessage(new TextMessage(text));
            }
        } catch (IOException ignored) { }
    }

    private void closeQuietly(WebSocketSession session) {
        try { session.close(); } catch (IOException ignored) { }
    }

    private String param(WebSocketSession session, String name) {
        URI uri = session.getUri();
        if (uri == null) return null;
        String value = UriComponentsBuilder.fromUri(uri).build().getQueryParams().getFirst(name);
        return value == null ? null : UriUtils.decode(value, StandardCharsets.UTF_8);
    }
}