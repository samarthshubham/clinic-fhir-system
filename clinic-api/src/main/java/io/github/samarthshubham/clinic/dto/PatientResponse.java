package io.github.samarthshubham.clinic.dto;

import java.time.LocalDate;

public record PatientResponse(
    String id,
    String firstName,
    String lastName,
    String dateOfBirth,
    String gender,
    String phone,
    String email,
    Boolean active,
    String mrn,
    LocalDate lastEncounterDate) {}
