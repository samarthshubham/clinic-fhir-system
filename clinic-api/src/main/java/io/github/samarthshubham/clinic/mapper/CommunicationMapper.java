package io.github.samarthshubham.clinic.mapper;

import io.github.samarthshubham.clinic.dto.MessageActor;
import io.github.samarthshubham.clinic.dto.MessageResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadSummary;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Communication;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.springframework.stereotype.Component;

@Component
public class CommunicationMapper {

  public static final String MESSAGE_CATEGORY_SYSTEM =
      "http://praxis.clinic/fhir/CodeSystem/message-category";
  public static final String PATIENT_MESSAGE = "patient-message";
  public static final String THREAD_STATUS_URL =
      "http://praxis.clinic/fhir/extension/thread-status";
  public static final String OPEN = "open";
  public static final String RESOLVED = "resolved";
  public static final String PATIENT_SENDER = "patient";
  public static final String PRACTITIONER_SENDER = "practitioner";
  static final int PREVIEW_LENGTH = 120;

  public Communication newThread(
      Patient patient,
      MessageActor sender,
      String clinicOrganizationId,
      String topic,
      String text,
      Instant sent) {
    Reference subject =
        new Reference("Patient/" + FhirValues.idOf(patient)).setDisplay(fullName(patient));
    Communication thread = message(subject, sender, clinicOrganizationId, text, sent);
    thread.getTopic().setText(topic);
    setThreadStatus(thread, OPEN);
    return thread;
  }

  public Communication reply(
      Communication thread,
      MessageActor sender,
      String clinicOrganizationId,
      String text,
      Instant sent) {
    Communication reply =
        message(thread.getSubject().copy(), sender, clinicOrganizationId, text, sent);
    reply.addInResponseTo(new Reference("Communication/" + FhirValues.idOf(thread)));
    return reply;
  }

  public boolean isThread(Communication communication) {
    return isPatientMessage(communication) && !communication.hasInResponseTo();
  }

  public boolean isPatientMessage(Communication communication) {
    return communication.getCategory().stream()
        .flatMap(category -> category.getCoding().stream())
        .anyMatch(
            coding ->
                MESSAGE_CATEGORY_SYSTEM.equals(coding.getSystem())
                    && PATIENT_MESSAGE.equals(coding.getCode()));
  }

  public String threadIdOf(Communication communication) {
    return communication.hasInResponseTo()
        ? FhirValues.referenceId(communication.getInResponseToFirstRep())
        : FhirValues.idOf(communication);
  }

  public String patientIdOf(Communication communication) {
    return FhirValues.referenceId(communication.getSubject(), "Patient");
  }

  public String threadStatus(Communication thread) {
    Extension status = thread.getExtensionByUrl(THREAD_STATUS_URL);
    return status != null && status.getValue() instanceof CodeType code && code.hasValue()
        ? code.getValue()
        : OPEN;
  }

  public void setThreadStatus(Communication thread, String status) {
    thread.getExtension().removeIf(extension -> THREAD_STATUS_URL.equals(extension.getUrl()));
    thread.addExtension(THREAD_STATUS_URL, new CodeType(status));
  }

  public boolean isUnreadFor(Communication message, MessageActor.Side reader) {
    return !message.hasReceived() && senderSide(message) != reader;
  }

  public void markReceived(Communication message, Instant received) {
    message.setReceived(Date.from(received));
  }

  public MessageResponse toMessage(Communication message) {
    return new MessageResponse(
        FhirValues.idOf(message),
        senderType(message),
        message.getSender().getDisplay(),
        text(message),
        FhirValues.offsetDateTime(message.getSentElement()),
        FhirValues.offsetDateTime(message.getReceivedElement()));
  }

  public MessageThreadSummary toSummary(
      Communication thread, List<Communication> replies, MessageActor.Side reader) {
    List<Communication> messages = inSentOrder(thread, replies);
    Communication last = messages.getLast();
    return new MessageThreadSummary(
        FhirValues.idOf(thread),
        patientIdOf(thread),
        thread.getSubject().getDisplay(),
        thread.getTopic().getText(),
        threadStatus(thread),
        FhirValues.offsetDateTime(last.getSentElement()),
        preview(text(last)),
        senderType(last),
        (int) messages.stream().filter(message -> isUnreadFor(message, reader)).count(),
        latestCareTeamName(messages));
  }

  public MessageThreadResponse toThread(
      Communication thread, List<Communication> replies, MessageActor.Side reader) {
    MessageThreadSummary summary = toSummary(thread, replies, reader);
    return new MessageThreadResponse(
        summary.id(),
        summary.patientId(),
        summary.patientName(),
        summary.topic(),
        summary.status(),
        summary.lastMessageAt(),
        summary.lastMessagePreview(),
        summary.lastSenderType(),
        summary.unreadCount(),
        summary.careTeamName(),
        inSentOrder(thread, replies).stream().map(this::toMessage).toList());
  }

  private Communication message(
      Reference subject,
      MessageActor sender,
      String clinicOrganizationId,
      String text,
      Instant sent) {
    Communication message = new Communication();
    message.setStatus(Communication.CommunicationStatus.COMPLETED);
    message.addCategory().addCoding().setSystem(MESSAGE_CATEGORY_SYSTEM).setCode(PATIENT_MESSAGE);
    message.setSubject(subject);
    message.setSender(
        new Reference((sender.isPatient() ? "Patient/" : "Practitioner/") + sender.id())
            .setDisplay(sender.name()));
    message.addRecipient(
        sender.isPatient()
            ? new Reference("Organization/" + clinicOrganizationId)
            : subject.copy());
    message.setSent(Date.from(sent));
    message.addPayload().setContent(new StringType(text));
    return message;
  }

  private static List<Communication> inSentOrder(
      Communication thread, List<Communication> replies) {
    return Stream.concat(Stream.of(thread), replies.stream())
        .sorted(
            Comparator.comparing(
                (Communication message) -> FhirValues.offsetDateTime(message.getSentElement()),
                Comparator.nullsFirst(Comparator.comparing(OffsetDateTime::toInstant))))
        .toList();
  }

  private static String latestCareTeamName(List<Communication> messagesInSentOrder) {
    return messagesInSentOrder.reversed().stream()
        .filter(message -> senderSide(message) == MessageActor.Side.CARE_TEAM)
        .map(message -> message.getSender().getDisplay())
        .filter(name -> name != null && !name.isBlank())
        .findFirst()
        .orElse(null);
  }

  private static MessageActor.Side senderSide(Communication message) {
    return "Patient".equals(message.getSender().getReferenceElement().getResourceType())
        ? MessageActor.Side.PATIENT
        : MessageActor.Side.CARE_TEAM;
  }

  private static String senderType(Communication message) {
    return senderSide(message) == MessageActor.Side.PATIENT ? PATIENT_SENDER : PRACTITIONER_SENDER;
  }

  private static String text(Communication message) {
    return message.hasPayload() && message.getPayloadFirstRep().hasContentStringType()
        ? message.getPayloadFirstRep().getContentStringType().getValue()
        : null;
  }

  private static String preview(String text) {
    if (text == null || text.length() <= PREVIEW_LENGTH) {
      return text;
    }
    return text.substring(0, PREVIEW_LENGTH - 1).stripTrailing() + "…";
  }

  private static String fullName(Patient patient) {
    return Stream.of(FhirValues.given(patient.getName()), FhirValues.family(patient.getName()))
        .filter(part -> part != null && !part.isBlank())
        .collect(Collectors.joining(" "));
  }
}
