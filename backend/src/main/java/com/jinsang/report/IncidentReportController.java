package com.jinsang.report;

import com.jinsang.auth.SessionAuth;
import com.jinsang.recording.RecordFailure;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/records", produces = MediaType.APPLICATION_JSON_VALUE)
class IncidentReportController {
    private final SessionAuth auth;
    private final IncidentReportService reports;

    IncidentReportController(SessionAuth auth, IncidentReportService reports) {
        this.auth = auth;
        this.reports = reports;
    }

    @GetMapping("/{recordId}/report")
    ResponseEntity<IncidentReportService.IncidentReport> report(@PathVariable String recordId,
                                                                HttpServletRequest request) {
        long ownerId = auth.authenticatedMemberId(request)
                .orElseThrow(() -> new RecordFailure(401, "AUTH_REQUIRED"));
        long id = RecordFailure.parseRecordId(recordId);
        IncidentReportService.IncidentReport body = reports.generate(ownerId, id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
