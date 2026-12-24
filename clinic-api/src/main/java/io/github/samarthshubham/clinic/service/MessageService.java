package io.github.samarthshubham.clinic.service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ReferenceClientParam;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import io.github.samarthshubham.clinic.dto.MessageActor;
import io.github.samarthshubham.clinic.dto.MessageResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadSummary;
import io.github.samarthshubham.clinic.dto.NewThreadRequest;
import io.github.samarthshubham.clinic.dto.PageResponse;
import io.github.samarthshubham.clinic.dto.ReplyRequest;
import io.github.samarthshubham.clinic.dto.UnreadCountResponse;
import io.github.samarthshubham.clinic.exception.MessageRequestException;
import io.github.samarthshubham.clinic.exception.MessagingUnavailableException;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.mapper.CommunicationMapper;
import io.github.samarthshubham.clinic.security.MessageThreadSubjects;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Communication;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Patient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class MessageService implements MessageThreadSubjects {

  private static final String CONVERSATION = "Conversation";
  private static final int SEARCH_PAGE_SIZE = 100;

  private final IGenericClient fhirClient;
  private final CommunicationMapper mapper;
  private final PatientService patientService;
  private final String clinicOrganizationId;

  public MessageService(
      IGenericClient fhirClient,
      CommunicationMapper mapper,
      PatientService patientService,
      @Value("${clinic.default-org-id}") String clinicOrganizationId) {
    this.fhirClient = fhirClient;
    this.mapper = mapper;
    this.patientService = patientService;
    this.clinicOrganizationId = clinicOrganizationId;
  }

  public PageResponse<MessageThreadSummary> listThreads(
      MessageActor reader, String status, String patientId) {
    List<Communication> messages = searchMessages(patientScope(reader, patientId));
    Map<String, List<Communication>> repliesByThread =
        messages.stream()
            .filter(Communication::hasInResponseTo)
            .collect(Collectors.groupingBy(mapper::threadIdOf));
    List<MessageThreadSummary> threads =
        messages.stream()
            .filter(mapper::isThread)
            .map(
                thread ->
                    mapper.toSummary(
                        thread,
                        repliesByThread.getOrDefault(thread.getIdElement().getIdPart(), List.of()),
                        reader.side()))
            .filter(summary -> status == null || status.equals(summary.status()))
            .sorted(
                Comparator.comparing(
                    MessageThreadSummary::lastMessageAt,
                    Comparator.nullsLast(
                        Comparator.comparing(OffsetDateTime::toInstant).reversed())))
            .toList();
    return new PageResponse<>(threads, threads.size());
  }

  public MessageThreadResponse openThread(MessageActor reader, String threadId) {
    Communication thread = findThread(reader, threadId);
    List<Communication> replies = repliesTo(thread);
    Instant now = Instant.now();
    for (Communication message : concat(thread, replies)) {
      if (mapper.isUnreadFor(message, reader.side())) {
        mapper.markReceived(message, now);
        fhirClient.update().resource(message).execute();
      }
    }
    return mapper.toThread(thread, replies, reader.side());
  }

  public MessageThreadResponse startThread(MessageActor sender, NewThreadRequest request) {
    requireSenderId(sender);
    String patientId = sender.isPatient() ? sender.id() : request.patientId();
    if (patientId == null) {
      throw new MessageRequestException("patientId is required");
    }
    Patient patient = patientService.findPatient(patientId);
    requireClinicRecipient(sender);
    Communication thread =
        mapper.newThread(
            patient, sender, clinicOrganizationId, request.topic(), request.text(), Instant.now());
    create(thread);
    return mapper.toThread(thread, List.of(), sender.side());
  }

  public MessageResponse reply(MessageActor sender, String threadId, ReplyRequest request) {
    requireSenderId(sender);
    Communication thread = findThread(sender, threadId);
    requireClinicRecipient(sender);
    Communication reply =
        mapper.reply(thread, sender, clinicOrganizationId, request.text(), Instant.now());
    create(reply);
    if (sender.isPatient() && CommunicationMapper.RESOLVED.equals(mapper.threadStatus(thread))) {
      mapper.setThreadStatus(thread, CommunicationMapper.OPEN);
      fhirClient.update().resource(thread).execute();
    }
    return mapper.toMessage(reply);
  }

  public MessageThreadResponse resolve(MessageActor reader, String threadId) {
    Communication thread = findThread(reader, threadId);
    if (!CommunicationMapper.RESOLVED.equals(mapper.threadStatus(thread))) {
      mapper.setThreadStatus(thread, CommunicationMapper.RESOLVED);
      fhirClient.update().resource(thread).execute();
    }
    return mapper.toThread(thread, repliesTo(thread), reader.side());
  }

  public UnreadCountResponse unreadCount(MessageActor reader) {
    int unread =
        (int)
            searchMessages(reader.isPatient() ? reader.id() : null).stream()
                .filter(message -> mapper.isUnreadFor(message, reader.side()))
                .count();
    return new UnreadCountResponse(unread);
  }

  @Override
  public Optional<String> patientIdOfThread(String threadId) {
    return readMessage(threadId).filter(mapper::isThread).map(mapper::patientIdOf);
  }

  private String patientScope(MessageActor reader, String patientId) {
    if (!reader.isPatient()) {
      return patientId;
    }
    if (patientId != null && !patientId.equals(reader.id())) {
      throw new ResourceNotFoundException("Patient", patientId);
    }
    return reader.id();
  }

  private Communication findThread(MessageActor reader, String threadId) {
    return readMessage(threadId)
        .filter(mapper::isThread)
        .filter(thread -> !reader.isPatient() || reader.id().equals(mapper.patientIdOf(thread)))
        .orElseThrow(() -> new ResourceNotFoundException(CONVERSATION, threadId));
  }

  private Optional<Communication> readMessage(String id) {
    try {
      return Optional.of(fhirClient.read().resource(Communication.class).withId(id).execute());
    } catch (ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException
        | ca.uhn.fhir.rest.server.exceptions.ResourceGoneException e) {
      return Optional.empty();
    }
  }

  private List<Communication> repliesTo(Communication thread) {
    String threadId = thread.getIdElement().getIdPart();
    return searchMessages(mapper.patientIdOf(thread)).stream()
        .filter(Communication::hasInResponseTo)
        .filter(message -> threadId.equals(mapper.threadIdOf(message)))
        .toList();
  }

  private List<Communication> searchMessages(String patientId) {
    var query =
        fhirClient
            .search()
            .forResource(Communication.class)
            .where(
                new TokenClientParam("category")
                    .exactly()
                    .systemAndCode(
                        CommunicationMapper.MESSAGE_CATEGORY_SYSTEM,
                        CommunicationMapper.PATIENT_MESSAGE));
    if (patientId != null) {
      query = query.and(new ReferenceClientParam("subject").hasId("Patient/" + patientId));
    }
    Bundle first = query.count(SEARCH_PAGE_SIZE).returnBundle(Bundle.class).execute();
    return FhirPages.resources(fhirClient, first, Communication.class);
  }

  private void create(Communication message) {
    String id = fhirClient.create().resource(message).execute().getId().getIdPart();
    message.setId(id);
  }

  private void requireClinicRecipient(MessageActor sender) {
    if (!sender.isPatient()) {
      return;
    }
    try {
      fhirClient.read().resource(Organization.class).withId(clinicOrganizationId).execute();
    } catch (ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException
        | ca.uhn.fhir.rest.server.exceptions.ResourceGoneException e) {
      log.error(
          "Clinic Organization/{} (clinic.default-org-id) does not exist, so patient messages"
              + " have no recipient",
          clinicOrganizationId);
      throw new MessagingUnavailableException();
    }
  }

  private static void requireSenderId(MessageActor sender) {
    if (sender.id() == null || sender.id().isBlank()) {
      throw new AccessDeniedException("The access token does not name a patient or practitioner");
    }
  }

  private static List<Communication> concat(Communication thread, List<Communication> replies) {
    return Stream.concat(Stream.of(thread), replies.stream()).toList();
  }
}
