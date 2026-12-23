package io.github.samarthshubham.clinic.dto;

import jakarta.validation.constraints.NotBlank;

public record AppointmentStatusRequest(@NotBlank String status) {}
