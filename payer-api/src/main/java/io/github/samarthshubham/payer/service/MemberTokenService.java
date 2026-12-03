package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.api.SearchTotalModeEnum;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import io.github.samarthshubham.payer.dto.OAuthTokenResponse;
import io.github.samarthshubham.payer.exception.OAuthException;
import io.github.samarthshubham.payer.mapper.MemberMapper;
import io.github.samarthshubham.payer.mapper.PageMapper;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.springframework.stereotype.Service;

@Service
public class MemberTokenService {
  public static final String MEMBER_ACCESS_GRANT = "urn:praxis:oauth:grant-type:member-access";

  private final ClientCredentialsService clientCredentials;
  private final TokenService tokens;
  private final IGenericClient fhirClient;

  public MemberTokenService(
      ClientCredentialsService clientCredentials, TokenService tokens, IGenericClient fhirClient) {
    this.clientCredentials = clientCredentials;
    this.tokens = tokens;
    this.fhirClient = fhirClient;
  }

  public OAuthTokenResponse exchange(
      String clientId, String clientSecret, String scope, String memberId, String birthDate) {
    var client = clientCredentials.authenticateClient(clientId, clientSecret);
    if (!client.memberAccess()) {
      throw OAuthException.unauthorizedClient();
    }
    if (scope != null && !TokenService.MEMBER_SCOPE.equals(scope)) {
      throw OAuthException.invalidScope("Only the member read and search scope is supported");
    }
    if (memberId == null || memberId.isBlank() || birthDate == null) {
      throw OAuthException.invalidRequest("member_id and birth_date are required");
    }
    LocalDate date;
    try {
      date = LocalDate.parse(birthDate);
    } catch (DateTimeParseException e) {
      throw OAuthException.invalidRequest("birth_date must be a full date");
    }
    Bundle result = members(memberId);
    var members = PageMapper.resources(result, Patient.class);
    if (members.size() != 1
        || (result.hasTotal() && result.getTotal() != 1)
        || result.getLink(Bundle.LINK_NEXT) != null) {
      throw OAuthException.invalidMemberGrant();
    }
    Patient member = members.getFirst();
    String patientId = member.getIdElement().getIdPart();
    if (!memberId.equals(MemberMapper.memberId(member))
        || !date.equals(MemberMapper.date(member.getBirthDateElement()))
        || patientId == null
        || !patientId.matches("[A-Za-z0-9.-]{1,64}")) {
      throw OAuthException.invalidMemberGrant();
    }
    return tokens.issueMemberToken(client.clientId(), patientId);
  }

  private Bundle members(String memberId) {
    try {
      return fhirClient
          .search()
          .forResource(Patient.class)
          .where(
              Patient.IDENTIFIER.exactly().systemAndCode(MemberMapper.MEMBER_ID_SYSTEM, memberId))
          .count(2)
          .totalMode(SearchTotalModeEnum.ACCURATE)
          .returnBundle(Bundle.class)
          .execute();
    } catch (BaseServerResponseException e) {
      throw OAuthException.memberDirectoryUnavailable();
    }
  }
}
