package io.github.samarthshubham.clinic.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import ca.uhn.fhir.context.FhirContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Appointment;
import org.hl7.fhir.r4.model.ServiceRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.web.client.RestClient;

class CrdClientContractTest {

  private static final Path OUTPUT_DIR = Path.of("target", "cds-out");

  private final ObjectMapper objectMapper = new ObjectMapper();
  private final CrdClient client =
      new CrdClient(
          mock(RestClient.class),
          mock(PayerTokenClient.class),
          FhirContext.forR4Cached(),
          objectMapper,
          "seed-default-org");

  static Stream<Arguments> goldenRequests() {
    return Stream.of(
        Arguments.of(
            "order-sign-request.json",
            "draft-mri-lumbar-spine",
            (Supplier<ServiceRequest>) CrdFixtures::mriOrder),
        Arguments.of(
            "order-sign-request-covered.json",
            "draft-cbc",
            (Supplier<ServiceRequest>) CrdFixtures::cbcOrder));
  }

  @ParameterizedTest
  @MethodSource("goldenRequests")
  void orderSignRequestEqualsTheGoldenFile(
      String fixture, String draftId, Supplier<ServiceRequest> mappedOrder) throws IOException {
    JsonNode golden = CrdFixtures.json(fixture);
    ServiceRequest draft = mappedOrder.get();
    draft.setId(draftId);

    JsonNode request =
        client.buildRequest(
            CrdClient.Hook.ORDER_SIGN,
            golden.path("hookInstance").asText(),
            draft,
            CrdFixtures.patient(golden),
            CrdFixtures.coverage(golden),
            CrdFixtures.practitioner(golden),
            CrdFixtures.practitioner(golden));

    Files.createDirectories(OUTPUT_DIR);
    Files.writeString(
        OUTPUT_DIR.resolve(fixture),
        objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(request) + "\n");
    assertThat(request).isEqualTo(golden);
  }

  static Stream<Arguments> mappedAppointments() {
    return Stream.of(
        Arguments.of("appointment-book-request.json", CrdFixtures.mriAppointment(), true),
        Arguments.of(
            "appointment-book-request-unassigned.json",
            CrdFixtures.mappedAppointment("seed-sandra-okafor", null),
            false));
  }

  @ParameterizedTest
  @MethodSource("mappedAppointments")
  void appointmentBookRequestFromMapperOutputEqualsTheGoldenFile(
      String fixture, Appointment booked, boolean assigned) throws IOException {
    JsonNode golden = CrdFixtures.json(fixture);

    JsonNode request =
        client.buildRequest(
            CrdClient.Hook.APPOINTMENT_BOOK,
            golden.path("hookInstance").asText(),
            booked,
            CrdFixtures.patient(golden),
            CrdFixtures.coverage(golden),
            assigned ? CrdFixtures.practitioner(golden) : null,
            assigned ? CrdFixtures.practitioner(golden) : CrdFixtures.frontDesk());

    Files.createDirectories(OUTPUT_DIR);
    Files.writeString(
        OUTPUT_DIR.resolve(fixture),
        objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(request) + "\n");
    assertThat(request).isEqualTo(golden);
  }

  @Test
  void appointmentBookNamesTheBookingUserRatherThanTheBookedPractitioner() {
    JsonNode golden = CrdFixtures.json("appointment-book-request.json");

    JsonNode request =
        client.buildRequest(
            CrdClient.Hook.APPOINTMENT_BOOK,
            golden.path("hookInstance").asText(),
            CrdFixtures.mriAppointment(),
            CrdFixtures.patient(golden),
            CrdFixtures.coverage(golden),
            CrdFixtures.practitioner(golden),
            CrdFixtures.frontDesk());

    assertThat(request.path("context").path("userId").asText())
        .isEqualTo("Practitioner/user-frontdesk");
    assertThat(request.path("prefetch").path("practitioner").path("id").asText())
        .isEqualTo("user-frontdesk");
    assertThat(request.path("context").path("appointments"))
        .isEqualTo(golden.path("context").path("appointments"));
  }
}
