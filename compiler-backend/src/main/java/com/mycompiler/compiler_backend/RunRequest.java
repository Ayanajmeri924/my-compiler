package com.mycompiler.compiler_backend;

import java.util.List;

public record RunRequest(String entry, List<SourceFile> files, String roomId, String key, String nickname) {
    public record SourceFile(String name, String content) {}
}