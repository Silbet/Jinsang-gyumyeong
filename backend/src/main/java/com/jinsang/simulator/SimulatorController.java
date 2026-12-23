package com.jinsang.simulator;

import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/simulator", produces = MediaType.APPLICATION_JSON_VALUE)
class SimulatorController {
    private final SessionAuth auth;
    private final SimulatorService service;

    SimulatorController(SessionAuth auth, SimulatorService service) {
        this.auth = auth;
        this.service = service;
    }

    @GetMapping("/scenarios")
    ResponseEntity<SimulatorService.ScenarioListResponse> scenarios(HttpServletRequest request) {
        auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.listScenarios());
    }

    @PostMapping(path = "/turn", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<SimulatorService.TurnResponse> turn(
            @RequestBody(required = false) SimulatorService.TurnRequest body,
            HttpServletRequest request) {
        if (!auth.isSameOriginMutation(request)) {
            throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        }
        auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.playTurn(body));
    }

    @PostMapping(path = "/evaluate", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<SimulatorService.EvaluateResponse> evaluate(
            @RequestBody(required = false) SimulatorService.EvaluateRequest body,
            HttpServletRequest request) {
        if (!auth.isSameOriginMutation(request)) {
            throw new RecordFailure(403, "REQUEST_ORIGIN_REJECTED");
        }
        auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.evaluate(body));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable() {
        return ResponseEntity.badRequest()
                .cacheControl(CacheControl.noStore())
                .body(Map.of("code", "INVALID_SIMULATOR_INPUT"));
    }
}
