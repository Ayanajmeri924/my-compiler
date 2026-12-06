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

    @PostMapping("/run")
    public RunResponse run(@RequestBody RunRequest request) {
        return executionService.execute(request.entry(), request.files(), request.stdin());
    }
}