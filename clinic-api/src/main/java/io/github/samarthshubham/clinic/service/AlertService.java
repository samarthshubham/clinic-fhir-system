package io.github.samarthshubham.clinic.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import io.github.samarthshubham.clinic.dto.AlertResponse;
import io.github.samarthshubham.clinic.dto.ClinicianAlert;
import io.github.samarthshubham.clinic.dto.PageResponse;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.mapper.FlagMapper;
import io.github.samarthshubham.clinic.mapper.PageMapper;
import java.time.Instant;
import java.util.Date;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Flag;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.Meta;
import org.springframework.stereotype.Service;

@Service
public class AlertService {

  private final IGenericClient fhirClient;
  private final FlagMapper flagMapper;

  public AlertService(IGenericClient fhirClient, FlagMapper flagMapper) {
    this.fhirClient = fhirClient;
    this.flagMapper = flagMapper;
  }

  public boolean raise(ClinicianAlert alert) {
    if (alert.kind() != ClinicianAlert.Kind.HIGH_SYSTOLIC_BP) {
      var outcome =
          fhirClient
              .create()
              .resource(flagMapper.toFhir(alert, Instant.now()))
              .conditionalByUrl(
                  "Flag?identifier="
                      + flagMapper.alertIdentifierSystem(alert)
                      + "|"
                      + flagMapper.alertKey(alert))
              .execute();
      return Boolean.TRUE.equals(outcome.getCreated());
    }
    Bundle existing =
        fhirClient
            .search()
            .forResource(Flag.class)
            .where(
                new TokenClientParam("identifier")
                    .exactly()
                    .systemAndCode(FlagMapper.ALERT_IDENTIFIER_SYSTEM, flagMapper.alertKey(alert)))
            .returnBundle(Bundle.class)
            .execute();
    if (!existing.getEntry().isEmpty()) {
      return false;
    }
    fhirClient.create().resource(flagMapper.toFhir(alert, Instant.now())).execute();
    return true;
  }

  public PageResponse<AlertResponse> getAlerts(String status) {
    var query =
        fhirClient
            .search()
            .forResource(Flag.class)
            .where(
                new TokenClientParam("identifier")
                    .exactly()
                    .codings(
                        new Coding().setSystem(FlagMapper.ALERT_IDENTIFIER_SYSTEM),
                        new Coding().setSystem(FlagMapper.PRIOR_AUTH_ALERT_IDENTIFIER_SYSTEM),
                        new Coding().setSystem(FlagMapper.DOCUMENT_REQUEST_ALERT_IDENTIFIER_SYSTEM),
                        new Coding()
                            .setSystem(FlagMapper.PRIOR_AUTH_OVERDUE_ALERT_IDENTIFIER_SYSTEM)));
    if (status != null) {
      query =
          query.and(
              new TokenClientParam("_tag")
                  .exactly()
                  .systemAndCode(FlagMapper.ALERT_STATUS_TAG_SYSTEM, status));
    }
    Bundle bundle = query.sort().descending("date").returnBundle(Bundle.class).execute();
    return PageMapper.toPage(bundle, Flag.class, flagMapper::toResponse);
  }

  public AlertResponse acknowledge(String id) {
    Flag flag;
    try {
      flag = fhirClient.read().resource(Flag.class).withId(id).execute();
    } catch (ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException e) {
      throw new ResourceNotFoundException("Flag", id);
    }
    String active = Flag.FlagStatus.ACTIVE.toCode();
    boolean taggedActive =
        flag.getMeta().getTag(FlagMapper.ALERT_STATUS_TAG_SYSTEM, active) != null;
    if (flag.getStatus() != Flag.FlagStatus.INACTIVE) {
      flagMapper.setStatus(flag, Flag.FlagStatus.INACTIVE);
      flag.getPeriod().setEnd(Date.from(Instant.now()));
      fhirClient.update().resource(flag).execute();
    }
    if (taggedActive) {
      fhirClient
          .meta()
          .delete()
          .onResource(new IdType("Flag", flag.getIdElement().getIdPart()))
          .meta(new Meta().addTag(FlagMapper.ALERT_STATUS_TAG_SYSTEM, active, null))
          .execute();
    }
    return flagMapper.toResponse(flag);
  }
}
