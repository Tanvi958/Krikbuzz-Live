package com.krikbuzzlive.chat;

import java.time.Instant;

public record ChatMessage(
        String type,
        long id,
        String matchId,
        long userId,
        String displayName,
        String text,
        Instant createdAt
) {
    public static final String TYPE_CHAT = "chat";
}
