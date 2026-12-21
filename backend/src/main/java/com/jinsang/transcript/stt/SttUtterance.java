package com.jinsang.transcript.stt;

import com.jinsang.transcript.Speaker;
import java.math.BigDecimal;

public record SttUtterance(
        Speaker speaker,
        String text,
        Integer startMs,
        Integer endMs,
        BigDecimal confidence
) {}
