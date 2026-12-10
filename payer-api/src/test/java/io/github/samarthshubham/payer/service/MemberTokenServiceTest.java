package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.support.TestAuth.CLIENT_ID;
import static io.github.samarthshubham.payer.support.TestAuth.CLIENT_SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.samarthshubham.payer.config.AuthProperties;
import io.github.samarthshubham.payer.exception.OAuthException;
import io.github.samarthshubham.payer.mapper.MemberMapper;
import io.github.samarthshubham.payer.security.SignedJwtVerifier;
import io.github.samarthshubham.payer.support.FhirClientStub;
import io.github.samarthshubham.payer.support.TestAuth;
import java.time.Clock;
import java.util.List;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class MemberTokenServiceTest {
  private static final String MEMBER_ID = "PHP-97214";
  private static final String PAYER_PATIENT = "member-sample-echo";
  private static final String BIRTH_DATE = "1980-05-15";

  private final FhirClientStub hapi = new FhirClientStub();
  private final AuthProperties properties = TestAuth.properties();
  private final MemberTokenService service = service(properties);

  @Test
  void authenticatesTheClinicAndIssuesPatientScopeForTheMatchedPayerPatient() {
    hapi.givenSearchResult(Patient.class, FhirClientStub.bundleOf(member(PAYER_PATIENT)));

    var result =
        service.exchange(
            new ClientAuthentication.Secret(CLIENT_ID, CLIENT_SECRET), null, MEMBER_ID, BIRTH_DATE);

    assertThat(hapi.lastSearchCriteria(Patient.class))
        .contains("identifier=" + MemberMapper.MEMBER_ID_SYSTEM + "|" + MEMBER_ID);
    assertThat(result.scope()).isEqualTo("patient/*.rs");
    assertThat(result.patient()).isEqualTo(PAYER_PATIENT);
    assertThat(result.accessToken()).isNotBlank();
  }

  @Test
  void requiresADistinctlyAuthorizedClientAndTheClientsSecret() {
    var client = properties.clients().getFirst();
    var withoutMemberGrant =
        new AuthProperties(
            properties.jwtSecret(),
            properties.issuer(),
            properties.accessTokenTtl(),
            properties.refreshTokenTtl(),
            properties.clientTokenTtl(),
            properties.users(),
            List.of(
                new AuthProperties.Client(
                    client.clientId(), client.clientSecretHash(), client.scopes(), false)),
            TestAuth.TOKEN_URL);

    assertError(
        "unauthorized_client",
        () ->
            service(withoutMemberGrant)
                .exchange(
                    new ClientAuthentication.Secret(CLIENT_ID, CLIENT_SECRET),
                    null,
                    MEMBER_ID,
                    BIRTH_DATE));
    assertError(
        "invalid_client",
        () ->
            service.exchange(
                new ClientAuthentication.Secret(CLIENT_ID, "wrong"), null, MEMBER_ID, BIRTH_DATE));
    assertThat(hapi.searchCount(Patient.class)).isZero();
  }

  @Test
  void rejectsAnotherScopeAndIncompleteOrInvalidIdentityParameters() {
    assertError(
        "invalid_scope",
        () ->
            service.exchange(
                new ClientAuthentication.Secret(CLIENT_ID, CLIENT_SECRET),
                "system/Patient.r",
                MEMBER_ID,
                BIRTH_DATE));
    assertError(
        "invalid_request",
        () ->
            service.exchange(
                new ClientAuthentication.Secret(CLIENT_ID, CLIENT_SECRET), null, null, BIRTH_DATE));
    assertError(
        "invalid_request",
        () ->
            service.exchange(
                new ClientAuthentication.Secret(CLIENT_ID, CLIENT_SECRET),
                null,
                MEMBER_ID,
                "1980"));
    assertThat(hapi.searchCount(Patient.class)).isZero();
  }

  @Test
  void rejectsMissingAmbiguousOrMismatchedMembers() {
    hapi.givenSearchResult(Patient.class, FhirClientStub.bundleOf());
    assertError(
        "invalid_grant",
        () ->
            service.exchange(
                new ClientAuthentication.Secret(CLIENT_ID, CLIENT_SECRET),
                null,
                MEMBER_ID,
                BIRTH_DATE));

    hapi.givenSearchResult(
        Patient.class, FhirClientStub.bundleOf(member(PAYER_PATIENT), member("duplicate")));
    assertError(
        "invalid_grant",
        () ->
            service.exchange(
                new ClientAuthentication.Secret(CLIENT_ID, CLIENT_SECRET),
                null,
                MEMBER_ID,
                BIRTH_DATE));

    hapi.givenSearchResult(Patient.class, FhirClientStub.bundleOf(member(PAYER_PATIENT)));
    assertError(
        "invalid_grant",
        () ->
            service.exchange(
                new ClientAuthentication.Secret(CLIENT_ID, CLIENT_SECRET),
                null,
                MEMBER_ID,
                "1980-05-16"));
  }

  private MemberTokenService service(AuthProperties config) {
    var tokens = TestAuth.tokenService(config);
    return new MemberTokenService(
        new ClientCredentialsService(
            config, new BCryptPasswordEncoder(), tokens, new SignedJwtVerifier(Clock.systemUTC())),
        tokens,
        hapi.client());
  }

  private static Patient member(String id) {
    var member = new Patient().setBirthDateElement(new DateType(BIRTH_DATE));
    member.setId(id);
    member.addIdentifier().setSystem(MemberMapper.MEMBER_ID_SYSTEM).setValue(MEMBER_ID);
    return member;
  }

  private static void assertError(String error, Runnable action) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(
            OAuthException.class, failure -> assertThat(failure.error()).isEqualTo(error));
  }
}
