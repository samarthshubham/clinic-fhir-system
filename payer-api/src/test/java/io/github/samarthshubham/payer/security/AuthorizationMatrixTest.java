package io.github.samarthshubham.payer.security;

import static io.github.samarthshubham.payer.security.AuthorizationMatrixTest.Caller.ANONYMOUS;
import static io.github.samarthshubham.payer.security.AuthorizationMatrixTest.Caller.CLINIC_API;
import static io.github.samarthshubham.payer.security.AuthorizationMatrixTest.Caller.MEMBER_A;
import static io.github.samarthshubham.payer.security.AuthorizationMatrixTest.Caller.MEMBER_B;
import static io.github.samarthshubham.payer.security.AuthorizationMatrixTest.Caller.SYSTEM_READER;
import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.samarthshubham.payer.cdshooks.CrdHookService;
import io.github.samarthshubham.payer.dto.AttachmentContent;
import io.github.samarthshubham.payer.dto.PageResponse;
import io.github.samarthshubham.payer.dto.PriorAuthReviewResponse;
import io.github.samarthshubham.payer.service.AuditEventService;
import io.github.samarthshubham.payer.service.AuthService;
import io.github.samarthshubham.payer.service.ClaimInquiryService;
import io.github.samarthshubham.payer.service.ClaimSubmitService;
import io.github.samarthshubham.payer.service.ClientCredentialsService;
import io.github.samarthshubham.payer.service.DirectoryService;
import io.github.samarthshubham.payer.service.MemberCoverageCheck;
import io.github.samarthshubham.payer.service.MemberCoverageService;
import io.github.samarthshubham.payer.service.MemberService;
import io.github.samarthshubham.payer.service.NextQuestionService;
import io.github.samarthshubham.payer.service.PriorAuthMetricsService;
import io.github.samarthshubham.payer.service.PriorAuthQueueService;
import io.github.samarthshubham.payer.service.PriorAuthReviewService;
import io.github.samarthshubham.payer.service.ProviderBulkExport;
import io.github.samarthshubham.payer.service.TokenService;
import io.github.samarthshubham.payer.service.ValueSetExpansionService;
import io.github.samarthshubham.payer.support.TestAuth;
import io.github.samarthshubham.payer.support.TestInteropProviders;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.hl7.fhir.r4.model.Group;
import org.hl7.fhir.r4.model.MedicationDispense;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ValueSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Every JSON endpoint and every interop operation × every kind of caller. Interop rows use the
 * test-only providers in {@link TestInteropProviders} until real providers exist; later stories add
 * their own rows here.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestInteropProviders.class)
class AuthorizationMatrixTest {

  enum Caller {
    ANONYMOUS,
    UM_REVIEWER,
    PAYER_ADMIN,
    CLINIC_API,
    SYSTEM_READER,
    MEMBER_A,
    MEMBER_B
  }

  private static final Set<Caller> EVERYONE = EnumSet.allOf(Caller.class);
  private static final Set<Caller> MEMBERS = EnumSet.of(MEMBER_A, MEMBER_B);
  private static final Set<Caller> STAFF = EnumSet.of(Caller.UM_REVIEWER, Caller.PAYER_ADMIN);
  private static final String FORM = "application/x-www-form-urlencoded";
  private static final String JSON = "application/json";
  private static final String FHIR_JSON = "application/fhir+json";
  private static final String GROUP_ID = "praxis-clinic-attribution";
  private static final String GROUP = "/fhir/Group/" + GROUP_ID;
  private static final String EXPORT_ID = "00000000-0000-0000-0000-000000000001";
  private static final String EMPTY_PARAMETERS = "{\"resourceType\":\"Parameters\"}";
  private static final String QUESTIONNAIRE_PACKAGE_FOR_A_CBC =
      """
      {"resourceType":"Parameters","parameter":[
        {"name":"coverage","resource":{"resourceType":"Coverage","id":"c1","status":"active",
          "beneficiary":{"reference":"Patient/member-a"},"payor":[{"display":"Praxis"}]}},
        {"name":"order","resource":{"resourceType":"ServiceRequest","id":"cbc","status":"draft",
          "intent":"order","subject":{"reference":"Patient/member-a"},
          "code":{"coding":[{"system":"http://loinc.org","code":"58410-2"}]}}}]}
      """;

  private static final String QUESTIONNAIRE_ERROR_REPORT =
      """
      {"resourceType":"Parameters","parameter":[
        {"name":"questionnaire",
          "valueCanonical":"http://praxishealthplan.example/fhir/Questionnaire/polysomnography"},
        {"name":"operationOutcome","resource":{"resourceType":"OperationOutcome",
          "issue":[{"severity":"error","code":"processing"}]}}]}
      """;

  private static final String NEXT_QUESTION =
      """
      {"resourceType":"QuestionnaireResponse","status":"in-progress"}
      """;

  private static final List<Endpoint> ENDPOINTS =
      List.of(
          json(
              "POST", "/api/auth/login", JSON, "{\"username\":\"u\",\"password\":\"p\"}", EVERYONE),
          json("POST", "/api/auth/refresh", JSON, "{\"refreshToken\":\"r\"}", EVERYONE),
          json("POST", "/oauth/token", FORM, "grant_type=client_credentials", EVERYONE),
          json("GET", "/actuator/health", null, null, EVERYONE),
          json("GET", "/api/directory", null, null, STAFF),
          json("GET", "/api/members?name=Nair", null, null, STAFF),
          json("GET", "/api/members/member-a", null, null, STAFF),
          json("GET", "/api/metrics/prior-auth?period=30d", null, null, STAFF),
          json("GET", "/api/prior-auths?status=pended", null, null, STAFF),
          json("GET", "/api/prior-auths?status=decided", null, null, STAFF),
          json("GET", "/api/prior-auths/claim-a", null, null, STAFF),
          json("GET", "/api/prior-auths/claim-a/attachments/0", null, null, STAFF),
          json(
              "POST",
              "/api/prior-auths/claim-a/decision",
              JSON,
              "{\"decision\":\"APPROVE\"}",
              EnumSet.of(Caller.UM_REVIEWER)),
          json(
              "POST",
              "/api/prior-auths/claim-a/document-request",
              null,
              null,
              EnumSet.of(Caller.UM_REVIEWER)),
          fhir("GET", "/fhir/metadata", null, EVERYONE),
          fhir("GET", "/fhir/Claim/claim-a", null, EnumSet.of(SYSTEM_READER, MEMBER_A)),
          fhir(
              "POST",
              "/fhir/Claim",
              "{\"resourceType\":\"Claim\",\"patient\":{\"reference\":\"Patient/member-a\"}}",
              EnumSet.of(CLINIC_API)),
          fhir("POST", "/fhir/Claim/$test-submit", EMPTY_PARAMETERS, EnumSet.of(CLINIC_API)),
          fhir(
              "POST",
              "/fhir/Claim/$submit",
              "{\"resourceType\":\"Bundle\",\"type\":\"collection\"}",
              EnumSet.of(CLINIC_API)),
          fhir(
              "POST",
              "/fhir/Claim/$inquire",
              "{\"resourceType\":\"Bundle\",\"type\":\"collection\"}",
              EnumSet.of(SYSTEM_READER)),
          fhir(
              "POST", "/fhir/Claim/$test-unmapped", EMPTY_PARAMETERS, EnumSet.noneOf(Caller.class)),
          fhir("GET", "/fhir/Questionnaire/q1", null, EnumSet.of(CLINIC_API, SYSTEM_READER)),
          fhir(
              "POST",
              "/fhir/Questionnaire/$questionnaire-package",
              QUESTIONNAIRE_PACKAGE_FOR_A_CBC,
              EnumSet.of(CLINIC_API, SYSTEM_READER)),
          fhir(
              "POST",
              "/fhir/Questionnaire/$log-questionnaire-errors",
              QUESTIONNAIRE_ERROR_REPORT,
              EnumSet.of(CLINIC_API, SYSTEM_READER)),
          fhir(
              "POST",
              "/fhir/Questionnaire/$next-question",
              NEXT_QUESTION,
              EnumSet.of(CLINIC_API, SYSTEM_READER)),
          fhir(
              "GET",
              "/fhir/ValueSet/$expand?url=http://example.org/vs",
              null,
              EnumSet.of(CLINIC_API, SYSTEM_READER)),
          fhir("GET", "/fhir/Group", null, EnumSet.of(CLINIC_API)),
          fhir("GET", GROUP, null, EnumSet.of(CLINIC_API)),
          fhir("GET", GROUP + "/$export", null, EnumSet.of(CLINIC_API)),
          fhir("POST", GROUP + "/$davinci-data-export", EMPTY_PARAMETERS, EnumSet.of(CLINIC_API)),
          fhir("GET", GROUP + "/$export-status?job=" + EXPORT_ID, null, EnumSet.of(CLINIC_API)),
          fhir("DELETE", GROUP + "/$export-status?job=" + EXPORT_ID, null, EnumSet.of(CLINIC_API)),
          fhir(
              "GET", GROUP + "/$export-file?file=0&job=" + EXPORT_ID, null, EnumSet.of(CLINIC_API)),
          fhir(
              "POST",
              "/fhir/Patient/$member-match",
              EMPTY_PARAMETERS,
              EnumSet.noneOf(Caller.class)),
          fhir("GET", "/fhir/Patient/$export", null, EnumSet.noneOf(Caller.class)),
          fhir(
              "GET",
              "/fhir/Patient/$export-status?job=" + EXPORT_ID,
              null,
              EnumSet.noneOf(Caller.class)),
          fhir(
              "GET",
              "/fhir/Patient/$export-file?file=0&job=" + EXPORT_ID,
              null,
              EnumSet.noneOf(Caller.class)),
          json("GET", "/cds-services", null, null, EVERYONE),
          cdsHook("/cds-services/order-sign-crd", EnumSet.of(CLINIC_API, SYSTEM_READER)),
          cdsHook("/cds-services/order-select-crd", EnumSet.of(CLINIC_API, SYSTEM_READER)));

  private final HttpClient http = HttpClient.newHttpClient();

  @LocalServerPort private int port;

  @Autowired private TokenService tokenService;

  @MockitoBean(answers = org.mockito.Answers.RETURNS_DEEP_STUBS)
  private IGenericClient payerHapiClient;

  @MockitoBean private AuditEventService auditEventService;
  @MockitoBean private AuthService authService;
  @MockitoBean private ClientCredentialsService clientCredentialsService;
  @MockitoBean private MemberService memberService;
  @MockitoBean private DirectoryService directoryService;
  @MockitoBean private PriorAuthMetricsService priorAuthMetricsService;
  @MockitoBean private PriorAuthQueueService priorAuthQueueService;
  @MockitoBean private PriorAuthReviewService priorAuthReviewService;
  @MockitoBean private CrdHookService crdHookService;
  @MockitoBean private ClaimSubmitService claimSubmitService;
  @MockitoBean private ClaimInquiryService claimInquiryService;
  @MockitoBean private ProviderBulkExport providerExport;
  @MockitoBean private MemberCoverageService memberCoverageService;
  @MockitoBean private NextQuestionService nextQuestionService;
  @MockitoBean private ValueSetExpansionService valueSetExpansionService;

  private static List<Resource> memberRecords(String id) {
    Reference patient = new Reference("Patient/" + id);
    return List.of(
        new Patient().setId(id),
        new Coverage().setBeneficiary(patient).setId(id),
        fixture(ExplanationOfBenefit.class, "pdex/professional-claim-eob.json")
            .setPatient(patient)
            .setId(id),
        new Encounter().setSubject(patient).setId(id),
        new Condition().setSubject(patient).setId(id),
        new Observation().setSubject(patient).setId(id),
        new MedicationDispense().setSubject(patient).setId(id));
  }

  @BeforeEach
  void stubAllowedOperations() throws IOException {
    for (String id : List.of(TestInteropProviders.MEMBER_A, TestInteropProviders.MEMBER_B)) {
      for (Resource record : memberRecords(id)) {
        doReturn(record).when(payerHapiClient).read(record.getClass(), id);
      }
    }
    when(payerHapiClient.search().byUrl(anyString()).returnBundle(Bundle.class).execute())
        .thenReturn(new Bundle().setType(Bundle.BundleType.SEARCHSET));
    when(claimSubmitService.submit(any(), any()))
        .thenReturn(new Bundle().setType(Bundle.BundleType.COLLECTION));
    when(nextQuestionService.nextQuestion(any())).thenReturn(new QuestionnaireResponse());
    when(valueSetExpansionService.expand(any(), any())).thenReturn(new ValueSet());
    when(claimInquiryService.inquire(any(), any())).thenReturn(new Parameters());
    when(memberCoverageService.check(any(), any()))
        .thenReturn(new MemberCoverageCheck(MemberCoverageCheck.Status.ACTIVE, "c1"));
    when(priorAuthQueueService.pended()).thenReturn(new PageResponse<>(List.of(), 0));
    when(priorAuthQueueService.decided()).thenReturn(new PageResponse<>(List.of(), 0));
    PriorAuthReviewResponse review =
        new PriorAuthReviewResponse(
            "claim-a",
            "PHP-PA-1",
            "Approved",
            false,
            false,
            false,
            List.of(),
            List.of(),
            List.of(),
            null,
            null,
            false,
            null);
    when(priorAuthReviewService.attachment(any(), anyInt()))
        .thenReturn(new AttachmentContent("text/plain", "note", new byte[0]));
    when(priorAuthReviewService.review(any())).thenReturn(review);
    when(priorAuthReviewService.requestDocuments(any())).thenReturn(review);
    when(priorAuthReviewService.decide(any(), any(), any())).thenReturn(review);
    when(providerExport.groupId(anyString()))
        .thenAnswer(
            invocation -> {
              requireRegisteredProvider(invocation.getArgument(0));
              return GROUP_ID;
            });
    when(providerExport.group(anyString(), anyString()))
        .thenAnswer(
            invocation -> {
              requireRegisteredProvider(invocation.getArgument(0));
              return fixture(Group.class, "pdex/provider-attribution-group.json");
            });
    when(providerExport.launch(anyString(), anyString(), any(), any(), anyString()))
        .thenAnswer(
            invocation -> {
              requireRegisteredProvider(invocation.getArgument(0));
              return EXPORT_ID;
            });
    when(providerExport.status(anyString(), anyString(), any(), anyString(), anyString()))
        .thenAnswer(
            invocation -> {
              requireRegisteredProvider(invocation.getArgument(0));
              return new ProviderBulkExport.Status(new ObjectMapper().createObjectNode(), null);
            });
    doAnswer(
            invocation -> {
              requireRegisteredProvider(invocation.getArgument(0));
              return null;
            })
        .when(providerExport)
        .cancel(anyString(), anyString(), any(), anyString());
    doAnswer(
            invocation -> {
              requireRegisteredProvider(invocation.getArgument(0));
              return null;
            })
        .when(providerExport)
        .download(
            anyString(),
            anyString(),
            any(),
            anyString(),
            org.mockito.ArgumentMatchers.anyInt(),
            any());
  }

  private static void requireRegisteredProvider(String clientId) {
    if (!TestAuth.CLIENT_ID.equals(clientId)) {
      throw new ForbiddenOperationException("Provider attribution is required");
    }
  }

  static Stream<Arguments> endpointsByCaller() {
    List<Arguments> cases = new ArrayList<>();
    List<Endpoint> endpoints = new ArrayList<>(ENDPOINTS);
    for (Resource record : memberRecords(TestInteropProviders.MEMBER_A)) {
      String path = "/fhir/" + record.fhirType();
      endpoints.add(
          fhir("GET", path + "/" + TestInteropProviders.MEMBER_A, null, Set.of(MEMBER_A)));
      endpoints.add(
          fhir("GET", path + "/" + TestInteropProviders.MEMBER_B, null, Set.of(MEMBER_B)));
      endpoints.add(fhir("GET", path, null, MEMBERS));
    }
    for (Endpoint endpoint : endpoints) {
      for (Caller caller : Caller.values()) {
        cases.add(Arguments.of(endpoint, caller));
      }
    }
    return cases.stream();
  }

  @ParameterizedTest(name = "{1} {0}")
  @MethodSource("endpointsByCaller")
  void eachCallerGetsExactlyItsAllowedEndpoints(Endpoint endpoint, Caller caller)
      throws IOException, InterruptedException {
    HttpResponse<String> response = send(endpoint, caller);

    if (endpoint.allowed().contains(caller)) {
      assertThat(response.statusCode()).isBetween(200, 299);
      return;
    }
    assertThat(response.statusCode()).isEqualTo(caller == ANONYMOUS ? 401 : 403);
    if (endpoint.fhir()) {
      assertThat(response.body()).contains("OperationOutcome");
    } else {
      assertThat(response.body()).contains("\"status\":" + response.statusCode());
    }
  }

  private HttpResponse<String> send(Endpoint endpoint, Caller caller)
      throws IOException, InterruptedException {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + endpoint.path()))
            .method(
                endpoint.method(),
                endpoint.body() == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(endpoint.body()));
    if (endpoint.path().contains("/Group/")) {
      request.header("Prefer", "respond-async");
    }
    if (endpoint.contentType() != null) {
      request.header("Content-Type", endpoint.contentType());
    }
    if (caller != ANONYMOUS) {
      request.header("Authorization", "Bearer " + token(caller));
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  private String token(Caller caller) {
    return switch (caller) {
      case ANONYMOUS -> throw new IllegalArgumentException("anonymous has no token");
      case UM_REVIEWER ->
          tokenService.issueStaffTokens(TestAuth.user(Role.UM_REVIEWER)).accessToken();
      case PAYER_ADMIN ->
          tokenService.issueStaffTokens(TestAuth.user(Role.PAYER_ADMIN)).accessToken();
      case CLINIC_API -> {
        var scopes = new ArrayList<>(TestAuth.CLIENT_SCOPES);
        scopes.add("system/Group.rs");
        yield tokenService.issueSystemToken(TestAuth.CLIENT_ID, scopes).accessToken();
      }
      case SYSTEM_READER ->
          tokenService.issueSystemToken("reader", List.of("system/*.rs")).accessToken();
      case MEMBER_A ->
          tokenService
              .issueMemberToken(TestAuth.CLIENT_ID, TestInteropProviders.MEMBER_A)
              .accessToken();
      case MEMBER_B ->
          tokenService
              .issueMemberToken(TestAuth.CLIENT_ID, TestInteropProviders.MEMBER_B)
              .accessToken();
    };
  }

  private static Endpoint json(
      String method, String path, String contentType, String body, Set<Caller> allowed) {
    return new Endpoint(method, path, contentType, body, allowed, false);
  }

  private static Endpoint cdsHook(String path, Set<Caller> allowed) {
    return new Endpoint("POST", path, JSON, "{\"hook\":\"order-sign\"}", allowed, true);
  }

  private static Endpoint fhir(String method, String path, String body, Set<Caller> allowed) {
    return new Endpoint(method, path, body == null ? null : FHIR_JSON, body, allowed, true);
  }

  record Endpoint(
      String method,
      String path,
      String contentType,
      String body,
      Set<Caller> allowed,
      boolean fhir) {
    @Override
    public String toString() {
      return method + " " + path;
    }
  }
}
