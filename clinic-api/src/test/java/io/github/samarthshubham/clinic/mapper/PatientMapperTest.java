package io.github.samarthshubham.clinic.mapper;

import static io.github.samarthshubham.clinic.support.GoldenFhir.assertMatchesGolden;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.github.samarthshubham.clinic.dto.PatientRequest;
import io.github.samarthshubham.clinic.dto.PatientResponse;
import io.github.samarthshubham.clinic.dto.PatientSummary;
import java.time.LocalDate;
import org.hl7.fhir.exceptions.FHIRException;
import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.Test;

class PatientMapperTest {

  private final PatientMapper mapper = new PatientMapper();

  @Test
  void mapsNameBirthDateGenderAndContacts() {
    Patient patient =
        mapper.toFhir(
            new PatientRequest(
                "Priya",
                "Nair",
                LocalDate.of(1985, 3, 14),
                "female",
                "+1-555-0100",
                "p@x.org",
                null));

    assertThat(patient.getNameFirstRep().getFamily()).isEqualTo("Nair");
    assertThat(patient.getNameFirstRep().getGivenAsSingleString()).isEqualTo("Priya");
    assertThat(patient.getBirthDateElement().getValueAsString()).isEqualTo("1985-03-14");
    assertThat(patient.getGender()).isEqualTo(AdministrativeGender.FEMALE);
    assertThat(patient.getTelecom())
        .extracting(ContactPoint::getSystem, ContactPoint::getValue)
        .containsExactly(
            tuple(ContactPoint.ContactPointSystem.PHONE, "+1-555-0100"),
            tuple(ContactPoint.ContactPointSystem.EMAIL, "p@x.org"));
  }

  @Test
  void genderIsCaseInsensitive() {
    Patient patient =
        mapper.toFhir(
            new PatientRequest(
                "Tony", "Stark", LocalDate.of(1970, 5, 29), "MALE", null, null, null));

    assertThat(patient.getGender()).isEqualTo(AdministrativeGender.MALE);
  }

  @Test
  void omitsTelecomWhenNoContactsGiven() {
    Patient patient =
        mapper.toFhir(
            new PatientRequest(
                "Tony", "Stark", LocalDate.of(1970, 5, 29), "male", null, null, null));

    assertThat(patient.getTelecom()).isEmpty();
  }

  @Test
  void onlyEmailIsMappedAsEmail() {
    Patient patient =
        mapper.toFhir(
            new PatientRequest(
                "Tony", "Stark", LocalDate.of(1970, 5, 29), "male", null, "t@x.org", null));

    assertThat(patient.getTelecom())
        .extracting(ContactPoint::getSystem)
        .containsExactly(ContactPoint.ContactPointSystem.EMAIL);
  }

  @Test
  void onlyPhoneIsMappedAsPhone() {
    Patient patient =
        mapper.toFhir(
            new PatientRequest(
                "Tony", "Stark", LocalDate.of(1970, 5, 29), "male", "555", null, null));

    assertThat(patient.getTelecom())
        .extracting(ContactPoint::getSystem)
        .containsExactly(ContactPoint.ContactPointSystem.PHONE);
  }

  @Test
  void unknownGenderIsRejected() {
    PatientRequest request =
        new PatientRequest("Tony", "Stark", LocalDate.of(1970, 5, 29), "robot", null, null, null);

    assertThatThrownBy(() -> mapper.toFhir(request)).isInstanceOf(FHIRException.class);
  }

  @Test
  void toResponseFlattensTheStoredPatient() {
    Patient patient =
        mapper.toFhir(
            new PatientRequest(
                "Priya",
                "Nair",
                LocalDate.of(1985, 3, 14),
                "female",
                "+1-555-0100",
                "p@x.org",
                null));
    patient.setActive(false);
    patient.setId("p1");

    assertThat(mapper.toResponse(patient))
        .isEqualTo(
            new PatientResponse(
                "p1",
                "Priya",
                "Nair",
                "1985-03-14",
                "female",
                "+1-555-0100",
                "p@x.org",
                false,
                null,
                null));
  }

  @Test
  void toResponseLeavesMissingFieldsNull() {
    Patient patient = new Patient();
    patient.setId("p1");

    assertThat(mapper.toResponse(patient))
        .isEqualTo(new PatientResponse("p1", null, null, null, null, null, null, null, null, null));
  }

  @Test
  void toSummaryUsesTheIdAsMrn() {
    Patient patient =
        mapper.toFhir(
            new PatientRequest(
                "Priya", "Nair", LocalDate.of(1985, 3, 14), "female", null, "p@x", null));
    patient.setId("p1");

    assertThat(mapper.toSummary(patient))
        .isEqualTo(
            new PatientSummary("p1", "Priya", "Nair", "1985-03-14", "female", "p1", null, "p@x"));
  }

  @Test
  void setsTheUsCoreProfileAndTheMrnIdentifier() {
    Patient patient =
        mapper.toFhir(
            new PatientRequest(
                "Priya", "Nair", LocalDate.of(1985, 3, 14), "female", null, null, "PX-1"));

    assertThat(patient.getMeta().hasProfile(UsCoreProfiles.PATIENT)).isTrue();
    assertThat(patient.getIdentifierFirstRep().getSystem()).isEqualTo(PatientMapper.MRN_SYSTEM);
    assertThat(patient.getIdentifierFirstRep().getValue()).isEqualTo("PX-1");
    assertThat(patient.getIdentifierFirstRep().getType().getCodingFirstRep().getCode())
        .isEqualTo("MR");
    patient.setId("p1");
    assertThat(mapper.toResponse(patient).mrn()).isEqualTo("PX-1");
    assertThat(mapper.toSummary(patient).mrn()).isEqualTo("PX-1");
  }

  @Test
  void patientMatchesTheGoldenFixture() {
    assertMatchesGolden(
        mapper.toFhir(
            new PatientRequest(
                "Priya",
                "Nair",
                LocalDate.of(1992, 7, 28),
                "female",
                "5551002002",
                "priya.nair@example.com",
                "PX-10000001")),
        "provider/patient.json");
  }
}
