package io.github.samarthshubham.clinic.dto;

import java.time.OffsetDateTime;

public record MessageThreadSummary(
    String id,
    String patientId,
    String patientName,
    String topic,
    String status,
    OffsetDateTime lastMessageAt,
    String lastMessagePreview,
    String lastSenderType,
    int unreadCount,
    String careTeamName) {}
