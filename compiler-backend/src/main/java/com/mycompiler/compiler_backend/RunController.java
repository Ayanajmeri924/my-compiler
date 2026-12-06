package com.mycompiler.compiler_backend;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "*")
public class RunController {

    private final CodeExecutionService executionService;

    public RunController(CodeExecutionService executionService) {
        this.executionService = executionService;
    }

    // Step 1 of a run: check the files, prepare everything, hand back a run id
    @PostMapping("/run/start")
    public StartResponse start(@RequestBody RunRequest request) {
        return executionService.prepare(request.entry(), request.files());
    }
}