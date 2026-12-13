package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import java.time.Instant;
import java.util.Date;
import java.util.TimeZone;
import java.util.UUID;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.InstantType;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;

final class PasSubscriptionNotifications {

  static final String TOPIC =
      "http://hl7.org/fhir/us/davinci-pas/SubscriptionTopic/PASSubscriptionTopic";

  private static final String BACKPORT = "http://hl7.org/fhir/uv/subscriptions-backport/";
  private static final String NOTIFICATION_PROFILE =
      BACKPORT + "StructureDefinition/backport-subscription-notification-r4";
  private static final String STATUS_PROFILE =
      BACKPORT + "StructureDefinition/backport-subscription-status-r4";

  private PasSubscriptionNotifications() {}

  static Bundle handshake(String subscriptionId, Instant now) {
    return history(subscriptionId, "requested", "handshake", 0, null, now);
  }

  static Bundle event(String subscriptionId, long eventNumber, Bundle response, Instant now) {
    return history(subscriptionId, "active", "event-notification", eventNumber, response, now);
  }

  private static Bundle history(
      String subscriptionId,
      String subscriptionStatus,
      String type,
      long events,
      Bundle focus,
      Instant now) {
    String subscription =
        QuestionnairePackageService.PAYER_BASE + "/Subscription/" + subscriptionId;
    String statusId = UUID.randomUUID().toString();
    String focusUrl = "urn:uuid:" + UUID.randomUUID();
    InstantType at =
        new InstantType(Date.from(now), TemporalPrecisionEnum.SECOND, TimeZone.getTimeZone("UTC"));

    Parameters status = new Parameters();
    status.setId(statusId);
    status.getMeta().addProfile(STATUS_PROFILE);
    status.addParameter().setName("subscription").setValue(new Reference(subscription));
    status.addParameter().setName("topic").setValue(new CanonicalType(TOPIC));
    status.addParameter().setName("status").setValue(new CodeType(subscriptionStatus));
    status.addParameter().setName("type").setValue(new CodeType(type));
    status
        .addParameter()
        .setName("events-since-subscription-start")
        .setValue(new StringType(Long.toString(events)));
    if (focus != null) {
      Parameters.ParametersParameterComponent event =
          status.addParameter().setName("notification-event");
      event.addPart().setName("event-number").setValue(new StringType(Long.toString(events)));
      event.addPart().setName("timestamp").setValue(at.copy());
      event.addPart().setName("focus").setValue(new Reference(focusUrl));
    }

    Bundle notification = new Bundle().setType(Bundle.BundleType.HISTORY);
    notification.getMeta().addProfile(NOTIFICATION_PROFILE);
    notification.setTimestampElement(at.copy());
    Bundle.BundleEntryComponent statusEntry =
        notification.addEntry().setFullUrl("urn:uuid:" + statusId).setResource(status);
    statusEntry.getRequest().setMethod(Bundle.HTTPVerb.GET).setUrl(subscription + "/$status");
    statusEntry.getResponse().setStatus("200");
    if (focus != null) {
      focus.setId(focusUrl.substring("urn:uuid:".length()));
      Bundle.BundleEntryComponent focusEntry =
          notification.addEntry().setFullUrl(focusUrl).setResource(focus);
      focusEntry.getRequest().setMethod(Bundle.HTTPVerb.POST).setUrl("Bundle");
      focusEntry.getResponse().setStatus("201");
    }
    return notification;
  }
}
