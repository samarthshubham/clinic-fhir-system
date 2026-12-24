package io.github.samarthshubham.clinic.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record MessageThreadResponse(
    String id,
    String patientId,
    String patientName,
    String topic,
    String status,
    OffsetDateTime lastMessageAt,
    String lastMessagePreview,
    String lastSenderType,
    int unreadCount,
    String careTeamName,
    List<MessageResponse> messages) {}
