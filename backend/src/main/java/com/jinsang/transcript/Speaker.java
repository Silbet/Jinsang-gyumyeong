package com.jinsang.transcript;

public enum Speaker {
    A,
    B,
    UNKNOWN;

    public boolean isAssignedRoleSpeaker() {
        return this == A || this == B;
    }

    public Speaker opposite() {
        return switch (this) {
            case A -> B;
            case B -> A;
            case UNKNOWN -> throw new IllegalStateException("UNKNOWN speaker has no opposite role");
        };
    }

    public static Speaker fromExternalLabel(String label) {
        if (label == null || label.isBlank()) {
            return UNKNOWN;
        }
        String normalized = label.trim().toUpperCase();
        return switch (normalized) {
            case "A", "SPEAKER_A", "0", "SPEAKER_0" -> A;
            case "B", "SPEAKER_B", "1", "SPEAKER_1" -> B;
            default -> UNKNOWN;
        };
    }
}
