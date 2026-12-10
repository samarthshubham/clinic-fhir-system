package io.github.samarthshubham.clinic.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import java.util.Objects;
import java.util.stream.Stream;

public record VitalsRequest(
    @NotBlank String patientId,
    String encounterId,
    @NotNull LocalDate effectiveDate,
    @Min(40) @Max(300) Integer systolicBp,
    @Min(20) @Max(200) Integer diastolicBp,
    @DecimalMin("0.5") @DecimalMax("500") Double weightKg,
    @DecimalMin("50") @DecimalMax("100") Double spo2Percent,
    @Min(20) @Max(300) Integer heartRateBpm,
    @DecimalMin("25") @DecimalMax("45") Double temperatureCelsius) {

  @AssertTrue(message = "at least one vital must be given")
  public boolean isAnyVitalGiven() {
    return Stream.of(
            systolicBp, diastolicBp, weightKg, spo2Percent, heartRateBpm, temperatureCelsius)
        .anyMatch(Objects::nonNull);
  }
}
