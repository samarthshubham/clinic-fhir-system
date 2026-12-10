package io.github.samarthshubham.clinic.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.rest.client.exceptions.FhirClientConnectionException;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.InternalErrorException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import io.github.samarthshubham.clinic.config.SecurityConfig;
import io.github.samarthshubham.clinic.controller.PatientController;
import io.github.samarthshubham.clinic.security.Role;
import io.github.samarthshubham.clinic.service.PatientService;
import io.github.samarthshubham.clinic.service.SnapshotService;
import io.github.samarthshubham.clinic.service.TimelineService;
import io.github.samarthshubham.clinic.service.TrendsService;
import io.github.samarthshubham.clinic.support.WithRole;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(PatientController.class)
@Import(SecurityConfig.class)
@WithRole(Role.ADMIN)
class GlobalExceptionHandlerTest {

  @Autowired private MockMvcTester mvc;

  @MockitoBean private PatientService patientService;
  @MockitoBean private SnapshotService snapshotService;
  @MockitoBean private TrendsService trendsService;
  @MockitoBean private TimelineService timelineService;

  @Test
  void resourceNotFoundBecomesNotFoundWithMessage() {
    when(patientService.getPatient("missing"))
        .thenThrow(new ResourceNotFoundException("Patient", "missing"));

    assertThat(getPatient("missing"))
        .hasStatus(HttpStatus.NOT_FOUND)
        .hasContentType(MediaType.APPLICATION_JSON)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":404,"message":"Patient with id 'missing' not found"}
            """);
  }

  @Test
  void referenceValidationBecomesUnprocessableEntity() {
    when(patientService.getPatient("p1"))
        .thenThrow(new ReferenceValidationException("Practitioner", "pr9"));

    assertThat(getPatient("p1"))
        .hasStatus(HttpStatus.UNPROCESSABLE_ENTITY)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":422,"message":"Referenced Practitioner with id 'pr9' does not exist"}
            """);
  }

  @Test
  void pasInputValidationReturnsBadRequestWithMessage() {
    when(patientService.getPatient("p1"))
        .thenThrow(new PasRequestException("The ordering Practitioner must have an NPI"));

    assertThat(getPatient("p1"))
        .hasStatus(HttpStatus.BAD_REQUEST)
        .hasContentType(MediaType.APPLICATION_JSON)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":400,"message":"The ordering Practitioner must have an NPI"}
            """);
  }

  @Test
  void unreachableFhirServerBecomesServiceUnavailableWithoutInternalDetail() {
    when(patientService.getPatient("p1"))
        .thenThrow(
            new FhirClientConnectionException(
                "Failed to connect to http://hapi-internal:8080/fhir/Patient/p1"));

    assertThat(getPatient("p1"))
        .hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":503,"message":"The FHIR server is unavailable. Try again later."}
            """);
  }

  static Stream<Arguments> fhirServerErrors() {
    return Stream.of(
        Arguments.of(new InternalErrorException("HAPI-0001: stack at ca.uhn.Foo"), 502),
        Arguments.of(new ForbiddenOperationException("Not allowed for Patient/p1"), 502),
        Arguments.of(new InvalidRequestException("Bad search parameter name=Jane Doe"), 400),
        Arguments.of(
            new ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException("Patient/x"), 404));
  }

  @ParameterizedTest
  @MethodSource("fhirServerErrors")
  void fhirServerErrorsAreSanitizedBeforeReachingTheClient(
      BaseServerResponseException failure, int expectedStatus) {
    when(patientService.getPatient("p1")).thenThrow(failure);

    MvcTestResult result = getPatient("p1");

    assertThat(result).hasStatus(expectedStatus);
    assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(expectedStatus);
    assertThat(result)
        .bodyJson()
        .extractingPath("$.message")
        .asString()
        .doesNotContain(failure.getMessage())
        .doesNotContain("HAPI")
        .doesNotContain("Jane Doe");
  }

  @Test
  void unexpectedExceptionBecomesInternalServerErrorWithGenericMessage() {
    when(patientService.getPatient("p1"))
        .thenThrow(new IllegalStateException("NPE in PatientMapper for Jane Doe"));

    assertThat(getPatient("p1"))
        .hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
        .hasContentType(MediaType.APPLICATION_JSON)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":500,"message":"Something went wrong. Try again later."}
            """);
  }

  @Test
  void accessDeniedStaysForbidden() {
    when(patientService.getPatient("p1")).thenThrow(new AccessDeniedException("no"));

    assertThat(getPatient("p1"))
        .hasStatus(HttpStatus.FORBIDDEN)
        .bodyJson()
        .isStrictlyEqualTo(
            """
            {"status":403,"message":"Access denied"}
            """);
  }

  @Test
  void malformedJsonBodyIsBadRequest() {
    MvcTestResult result =
        mvc.post()
            .uri("/api/patients")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{not json")
            .exchange();

    assertThat(result)
        .hasStatus(HttpStatus.BAD_REQUEST)
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo(400);
  }

  @Test
  void unsupportedMethodKeepsItsStatus() {
    assertThat(mvc.delete().uri("/api/patients/{id}", "p1").exchange())
        .hasStatus(HttpStatus.METHOD_NOT_ALLOWED)
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo(405);
  }

  @Test
  void validationErrorsAreJoinedIntoOneMessage() {
    MvcTestResult result =
        mvc.post()
            .uri("/api/patients")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"firstName\":\"Priya\",\"lastName\":\"Nair\"}")
            .exchange();

    assertThat(result)
        .hasStatus(HttpStatus.BAD_REQUEST)
        .bodyJson()
        .extractingPath("$.status")
        .isEqualTo(400);
    assertThat(result)
        .bodyJson()
        .extractingPath("$.message")
        .asString()
        .satisfies(
            message ->
                assertThat(List.of(message.split(", ")))
                    .containsExactlyInAnyOrder("must not be null", "must not be blank"));
  }

  private MvcTestResult getPatient(String id) {
    return mvc.get().uri("/api/patients/{id}", id).exchange();
  }
}
