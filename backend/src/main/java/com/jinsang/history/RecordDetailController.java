package com.jinsang.history;

import com.jinsang.auth.RecordDetailSession;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/records", produces = MediaType.APPLICATION_JSON_VALUE)
class RecordDetailController {
    private final RecordDetailSession sessions;
    private final RecordDetailService details;

    RecordDetailController(RecordDetailSession sessions, RecordDetailService details) {
        this.sessions = sessions;
        this.details = details;
    }

    @GetMapping("/{recordId}")
    ResponseEntity<?> detail(@PathVariable String recordId, HttpServletRequest request) {
        var owner = sessions.memberId(request);
        if (owner.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "AUTH_REQUIRED");
        }
        long id;
        try {
            id = Long.parseLong(recordId);
            if (id < 1 || !Long.toString(id).equals(recordId)) {
                return error(HttpStatus.BAD_REQUEST, "INVALID_RECORD_ID");
            }
        } catch (NumberFormatException exception) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_RECORD_ID");
        }
        try {
            var detail = details.find(owner.getAsLong(), id);
            return detail.isPresent()
                    ? ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(detail.get())
                    : error(HttpStatus.NOT_FOUND, "RECORD_NOT_FOUND");
        } catch (RecordDetailService.ResultNotReady exception) {
            return error(HttpStatus.SERVICE_UNAVAILABLE, "RECORD_RESULT_UNAVAILABLE");
        }
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("code", code));
    }
}
