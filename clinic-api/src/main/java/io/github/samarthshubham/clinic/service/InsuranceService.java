package io.github.samarthshubham.clinic.service;

import io.github.samarthshubham.clinic.client.PdexClient;
import io.github.samarthshubham.clinic.config.PayerApiProperties;
import io.github.samarthshubham.clinic.dto.InsuranceResponse;
import io.github.samarthshubham.clinic.mapper.InsuranceMapper;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class InsuranceService {
  private static final InsuranceResponse UNLINKED =
      new InsuranceResponse(null, List.of(), List.of());

  private final CoverageService coverages;
  private final PatientService patients;
  private final PdexClient payer;
  private final PayerApiProperties properties;
  private final InsuranceMapper mapper;

  public InsuranceService(
      CoverageService coverages,
      PatientService patients,
      PdexClient payer,
      PayerApiProperties properties,
      InsuranceMapper mapper) {
    this.coverages = coverages;
    this.patients = patients;
    this.payer = payer;
    this.properties = properties;
    this.mapper = mapper;
  }

  public InsuranceResponse get(String patientId) {
    var memberId = coverages.memberIdForPayer(patientId, properties.payerId());
    if (memberId.isEmpty()) {
      return UNLINKED;
    }
    String birthDate = patients.getPatient(patientId).dateOfBirth();
    if (birthDate == null || !birthDate.matches("\\d{4}-\\d{2}-\\d{2}")) {
      return UNLINKED;
    }
    return payer
        .exchange(memberId.get(), LocalDate.parse(birthDate))
        .map(
            token ->
                mapper.toResponse(payer.coverages(token), payer.benefits(token), LocalDate.now()))
        .orElse(UNLINKED);
  }
}
