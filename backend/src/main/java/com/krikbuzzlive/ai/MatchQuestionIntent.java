package com.krikbuzzlive.ai;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public enum MatchQuestionIntent {
    TOP_SCORER,
    CURRENT_SCORE,
    WICKETS,
    OVERS,
    RUN_RATE,
    UNSUPPORTED;

    public static final List<String> LABELS = Arrays.stream(values()).map(Enum::name).toList();

    public static MatchQuestionIntent parseStrict(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNSUPPORTED;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (MatchQuestionIntent intent : values()) {
            if (intent.name().equals(normalized)) {
                return intent;
            }
        }
        return UNSUPPORTED;
    }
}
