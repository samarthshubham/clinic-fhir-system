package io.github.samarthshubham.clinic.dto;

import java.time.OffsetDateTime;

public record MessageResponse(
    String id,
    String senderType,
    String senderName,
    String text,
    OffsetDateTime sentAt,
    OffsetDateTime readAt) {}
