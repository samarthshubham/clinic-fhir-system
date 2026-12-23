package io.github.samarthshubham.clinic.service;

import static io.github.samarthshubham.clinic.support.FhirClientStub.bundleOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import io.github.samarthshubham.clinic.dto.PageResponse;
import io.github.samarthshubham.clinic.dto.PatientRequest;
import io.github.samarthshubham.clinic.dto.PatientResponse;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.mapper.PatientMapper;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import java.time.LocalDate;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class PatientServiceTest {

  private FhirClientStub fhir;
  private PatientService service;

  @BeforeEach
  void setUp() {
    fhir = new FhirClientStub();
    service = new PatientService(fhir.client(), new PatientMapper());
  }

  @Test
  void createStoresMappedPatientAndReturnsTheStoredCopy() {
    PatientResponse patient =
        service.createPatient(
            new PatientRequest(
                "Priya", "Nair", LocalDate.of(1985, 3, 14), "female", null, null, "PX-00000042"));

    assertThat(fhir.created()).singleElement().isInstanceOf(Patient.class);
    assertThat(patient)
        .isEqualTo(
            new PatientResponse(
                "1",
                "Priya",
                "Nair",
                "1985-03-14",
                "female",
                null,
                null,
                null,
                "PX-00000042",
                null));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void createWithoutMrnGeneratesOne(String mrn) {
    PatientResponse patient =
        service.createPatient(
            new PatientRequest(
                "Priya", "Nair", LocalDate.of(1985, 3, 14), "female", null, null, mrn));

    assertThat(patient.mrn()).matches("PX-\\d{8}");
    assertThat(fhir.stored(Patient.class, "1").getIdentifierFirstRep().getSystem())
        .isEqualTo(PatientMapper.MRN_SYSTEM);
  }

  @Test
  void generatedMrnThatIsAlreadyTakenIsReplaced() {
    Patient taken = new Patient();
    taken.setId("other");
    fhir.givenSearchResult(Patient.class, bundleOf(taken), new Bundle());

    PatientResponse patient =
        service.createPatient(
            new PatientRequest(
                "Priya", "Nair", LocalDate.of(1985, 3, 14), "female", null, null, null));

    assertThat(fhir.searchCount(Patient.class)).isEqualTo(2);
    assertThat(fhir.lastSearchCriteria(Patient.class).get(0))
        .startsWith("identifier=" + PatientMapper.MRN_SYSTEM + "|PX-");
    assertThat(patient.mrn()).matches("PX-\\d{8}");
  }

  @Test
  void createFailsWhenEveryGeneratedMrnIsTaken() {
    Patient taken = new Patient();
    taken.setId("other");
    fhir.givenSearchResult(Patient.class, bundleOf(taken));
    PatientRequest request =
        new PatientRequest("Priya", "Nair", LocalDate.of(1985, 3, 14), "female", null, null, null);

    assertThatThrownBy(() -> service.createPatient(request))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("No unused MRN after 5 attempts");
    assertThat(fhir.created()).isEmpty();
  }

  @Test
  void generatedMrnsDiffer() {
    assertThat(PatientService.newMrn()).isNotEqualTo(PatientService.newMrn());
  }

  @Test
  void getReturnsStoredPatientAsResponse() {
    fhir.givenStored(new Patient().setActive(true), "p1");

    assertThat(service.getPatient("p1"))
        .isEqualTo(new PatientResponse("p1", null, null, null, null, null, null, true, null, null));
  }

  @Test
  void findReturnsStoredFhirPatient() {
    fhir.givenStored(new Patient(), "p1");

    assertThat(service.findPatient("p1").getIdElement().getIdPart()).isEqualTo("p1");
  }

  @Test
  void getUnknownPatientThrowsNotFound() {
    assertThatThrownBy(() -> service.getPatient("missing"))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("Patient with id 'missing' not found");
  }

  @Test
  void getPropagatesOtherServerErrors() {
    fhir.givenReadFails(Patient.class, "x", new InternalErrorException("FHIR server error"));

    assertThatThrownBy(() -> service.getPatient("x")).isInstanceOf(InternalErrorException.class);
  }

  @Test
  void searchWithoutFiltersListsAllPatients() {
    Patient first = new Patient().setActive(true);
    first.setId("p1");
    Patient second = new Patient().setActive(false);
    second.setId("p2");
    fhir.givenSearchResult(Patient.class, bundleOf(first, second));

    PageResponse<PatientResponse> page = service.searchPatients(null, null, true);

    assertThat(page.items()).extracting(PatientResponse::id).containsExactly("p1", "p2");
    assertThat(page.total()).isEqualTo(2);
    assertThat(fhir.lastSearchCriteria(Patient.class)).isEmpty();
  }

  @Test
  void searchFiltersByNameAndBirthDate() {
    service.searchPatients("Nair", LocalDate.of(1985, 3, 14), true);

    assertThat(fhir.lastSearchCriteria(Patient.class))
        .containsExactlyInAnyOrder("name=Nair", "birthdate=1985-03-14");
  }

  @Test
  void searchFiltersByNameOnly() {
    service.searchPatients("Nair", null, true);

    assertThat(fhir.lastSearchCriteria(Patient.class)).containsExactly("name=Nair");
  }

  @Test
  void searchFiltersByBirthDateOnly() {
    service.searchPatients(null, LocalDate.of(1985, 3, 14), true);

    assertThat(fhir.lastSearchCriteria(Patient.class)).containsExactly("birthdate=1985-03-14");
  }

  @Test
  void blankNameIsIgnored() {
    service.searchPatients("  ", null, true);

    assertThat(fhir.lastSearchCriteria(Patient.class)).isEmpty();
  }

  @Test
  void searchAddsTheLatestEncounterDateWithOneSearchForThePage() {
    fhir.givenSearchResult(Patient.class, bundleOf(patient("p1"), patient("p2"), patient("p3")));
    fhir.givenSearchResult(
        Encounter.class,
        bundleOf(
            encounter("p2", "2026-11-20T09:30:00+05:30"),
            encounter("p1", "2026-10-02"),
            encounter("p2", "2026-06-15"),
            encounter("p1", null)));

    PageResponse<PatientResponse> page = service.searchPatients(null, null, true);

    assertThat(page.items())
        .extracting(PatientResponse::id, PatientResponse::lastEncounterDate)
        .containsExactly(
            tuple("p1", LocalDate.of(2026, 10, 2)),
            tuple("p2", LocalDate.of(2026, 11, 20)),
            tuple("p3", null));
    assertThat(fhir.searches(Encounter.class))
        .singleElement()
        .asInstanceOf(InstanceOfAssertFactories.LIST)
        .containsExactly("subject=Patient/p1,Patient/p2,Patient/p3", "_sort=-date", "_count=200");
  }

  @Test
  void searchFollowsEncounterPagesUntilEveryPatientHasADate() {
    fhir.givenSearchResult(Patient.class, bundleOf(patient("p1"), patient("p2")));
    Bundle first = bundleOf(encounter("p1", "2026-10-02"));
    first.addLink().setRelation(Bundle.LINK_NEXT).setUrl("page-2");
    fhir.givenSearchResult(Encounter.class, first);
    fhir.givenPage("page-2", bundleOf(encounter("p2", "2026-03-09")));

    assertThat(service.searchPatients(null, null, true).items())
        .extracting(PatientResponse::lastEncounterDate)
        .containsExactly(LocalDate.of(2026, 10, 2), LocalDate.of(2026, 3, 9));
    assertThat(fhir.searchCount(Encounter.class)).isEqualTo(1);
  }

  @Test
  void emptySearchDoesNotLookForEncounters() {
    assertThat(service.searchPatients("nobody", null, true).items()).isEmpty();
    assertThat(fhir.searchCount(Encounter.class)).isZero();
  }

  @Test
  void searchWithoutClinicalAccessDoesNotReadEncounters() {
    fhir.givenSearchResult(Patient.class, bundleOf(patient("p1")));

    assertThat(service.searchPatients(null, null, false).items())
        .extracting(PatientResponse::lastEncounterDate)
        .containsExactly((LocalDate) null);
    assertThat(fhir.searchCount(Encounter.class)).isZero();
  }

  private static Patient patient(String id) {
    Patient patient = new Patient();
    patient.setId(id);
    return patient;
  }

  private static Encounter encounter(String patientId, String start) {
    Encounter encounter = new Encounter();
    encounter.setSubject(new Reference("Patient/" + patientId));
    if (start != null) {
      encounter.setPeriod(new Period().setStartElement(new DateTimeType(start)));
    }
    return encounter;
  }
}
