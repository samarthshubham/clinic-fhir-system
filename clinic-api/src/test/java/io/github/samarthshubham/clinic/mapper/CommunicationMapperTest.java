package io.github.samarthshubham.clinic.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.samarthshubham.clinic.dto.MessageActor;
import io.github.samarthshubham.clinic.dto.MessageResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadSummary;
import java.time.Instant;
import java.util.List;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.Communication;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.Test;

class CommunicationMapperTest {

  static final String TOPIC = "Home cuff reads higher in the mornings";
  static final String TEXT =
      "My home cuff reads about 150 over 95 most mornings since the dose change.";
  private static final Instant SENT = Instant.parse("2026-12-01T08:30:00Z");
  private static final MessageActor TONY = MessageActor.patient("p1", "Tony Stark");
  private static final MessageActor DR_PATEL = MessageActor.careTeam("pr1", "Anika Patel");

  private final CommunicationMapper mapper = new CommunicationMapper();

  @Test
  void aPatientsFirstMessageIsACompletedCommunicationToTheClinicWithTheTopic() {
    Communication thread = patientThread();

    assertThat(thread.getStatus()).isEqualTo(Communication.CommunicationStatus.COMPLETED);
    assertThat(thread.getCategoryFirstRep().getCodingFirstRep().getSystem())
        .isEqualTo("http://praxis.clinic/fhir/CodeSystem/message-category");
    assertThat(thread.getCategoryFirstRep().getCodingFirstRep().getCode())
        .isEqualTo("patient-message");
    assertThat(thread.getSubject().getReference()).isEqualTo("Patient/p1");
    assertThat(thread.getSubject().getDisplay()).isEqualTo("Tony Stark");
    assertThat(thread.getSender().getReference()).isEqualTo("Patient/p1");
    assertThat(thread.getRecipient())
        .singleElement()
        .satisfies(
            recipient -> assertThat(recipient.getReference()).isEqualTo("Organization/org1"));
    assertThat(thread.getSent().toInstant()).isEqualTo(SENT);
    assertThat(thread.getPayloadFirstRep().getContentStringType().getValue()).isEqualTo(TEXT);
    assertThat(thread.getTopic().getText()).isEqualTo(TOPIC);
    assertThat(thread.hasInResponseTo()).isFalse();
    assertThat(thread.hasReceived()).isFalse();
    assertThat(
            ((CodeType) thread.getExtensionByUrl(CommunicationMapper.THREAD_STATUS_URL).getValue())
                .getValue())
        .isEqualTo("open");
    assertThat(mapper.isThread(thread)).isTrue();
    assertThat(mapper.threadIdOf(thread)).isEqualTo("c1");
    assertThat(mapper.patientIdOf(thread)).isEqualTo("p1");
  }

  @Test
  void aCareTeamReplyIsSentByThePractitionerToThePatientInResponseToTheFirstMessage() {
    Communication reply = mapper.reply(patientThread(), DR_PATEL, "org1", "Please log them.", SENT);

    assertThat(reply.getSender().getReference()).isEqualTo("Practitioner/pr1");
    assertThat(reply.getSender().getDisplay()).isEqualTo("Anika Patel");
    assertThat(reply.getRecipientFirstRep().getReference()).isEqualTo("Patient/p1");
    assertThat(reply.getSubject().getReference()).isEqualTo("Patient/p1");
    assertThat(reply.getInResponseToFirstRep().getReference()).isEqualTo("Communication/c1");
    assertThat(reply.hasTopic()).isFalse();
    assertThat(reply.hasExtension(CommunicationMapper.THREAD_STATUS_URL)).isFalse();
    assertThat(mapper.isThread(reply)).isFalse();
    assertThat(mapper.isPatientMessage(reply)).isTrue();
    assertThat(mapper.threadIdOf(reply)).isEqualTo("c1");
  }

  @Test
  void aConversationStartedByTheCareTeamIsAddressedToThePatient() {
    Communication thread = mapper.newThread(tony(), DR_PATEL, "org1", TOPIC, TEXT, SENT);

    assertThat(thread.getSender().getReference()).isEqualTo("Practitioner/pr1");
    assertThat(thread.getRecipientFirstRep().getReference()).isEqualTo("Patient/p1");
  }

  @Test
  void threadStatusDefaultsToOpenAndIsReplacedWhenSet() {
    Communication thread = patientThread();
    thread.getExtension().clear();
    assertThat(mapper.threadStatus(thread)).isEqualTo("open");

    mapper.setThreadStatus(thread, CommunicationMapper.RESOLVED);
    mapper.setThreadStatus(thread, CommunicationMapper.RESOLVED);

    assertThat(thread.getExtensionsByUrl(CommunicationMapper.THREAD_STATUS_URL)).hasSize(1);
    assertThat(mapper.threadStatus(thread)).isEqualTo("resolved");
  }

  @Test
  void otherCategoriesAreNotPatientMessages() {
    Communication other = new Communication();
    other.addCategory().addCoding().setSystem("http://example.org").setCode("patient-message");

    assertThat(mapper.isPatientMessage(other)).isFalse();
    assertThat(mapper.isThread(other)).isFalse();
  }

  @Test
  void onlyTheOtherSidesMessagesWithoutReceivedAreUnread() {
    Communication thread = patientThread();

    assertThat(mapper.isUnreadFor(thread, MessageActor.Side.CARE_TEAM)).isTrue();
    assertThat(mapper.isUnreadFor(thread, MessageActor.Side.PATIENT)).isFalse();

    mapper.markReceived(thread, SENT.plusSeconds(60));

    assertThat(mapper.isUnreadFor(thread, MessageActor.Side.CARE_TEAM)).isFalse();
    assertThat(mapper.toMessage(thread).readAt().toInstant()).isEqualTo(SENT.plusSeconds(60));
  }

  @Test
  void summaryDescribesTheLatestMessageAndCountsUnreadOnesForTheReader() {
    Communication thread = patientThread();
    Communication reply =
        mapper.reply(thread, DR_PATEL, "org1", "Please log them.", SENT.plusSeconds(3600));
    reply.setId("c2");

    MessageThreadSummary forCareTeam =
        mapper.toSummary(thread, List.of(reply), MessageActor.Side.CARE_TEAM);
    MessageThreadSummary forPatient =
        mapper.toSummary(thread, List.of(reply), MessageActor.Side.PATIENT);

    assertThat(forCareTeam.id()).isEqualTo("c1");
    assertThat(forCareTeam.patientId()).isEqualTo("p1");
    assertThat(forCareTeam.patientName()).isEqualTo("Tony Stark");
    assertThat(forCareTeam.topic()).isEqualTo(TOPIC);
    assertThat(forCareTeam.status()).isEqualTo("open");
    assertThat(forCareTeam.lastMessageAt().toInstant()).isEqualTo(SENT.plusSeconds(3600));
    assertThat(forCareTeam.lastMessagePreview()).isEqualTo("Please log them.");
    assertThat(forCareTeam.lastSenderType()).isEqualTo("practitioner");
    assertThat(forCareTeam.unreadCount()).isEqualTo(1);
    assertThat(forPatient.unreadCount()).isEqualTo(1);
    assertThat(forPatient.careTeamName()).isEqualTo(DR_PATEL.name());
  }

  @Test
  void careTeamNameIsTheLatestCareTeamSenderEvenAfterThePatientWritesAgain() {
    Communication thread = patientThread();
    Communication answer =
        mapper.reply(thread, DR_PATEL, "org1", "Please log them.", SENT.plusSeconds(60));
    Communication followUp = mapper.reply(thread, TONY, "org1", "Will do.", SENT.plusSeconds(120));

    assertThat(
            mapper
                .toThread(thread, List.of(followUp, answer), MessageActor.Side.PATIENT)
                .careTeamName())
        .isEqualTo(DR_PATEL.name());
  }

  @Test
  void careTeamNameIsNullUntilTheCareTeamHasWritten() {
    assertThat(
            mapper.toSummary(patientThread(), List.of(), MessageActor.Side.PATIENT).careTeamName())
        .isNull();
  }

  @Test
  void threadListsMessagesOldestFirst() {
    Communication thread = patientThread();
    Communication reply =
        mapper.reply(thread, DR_PATEL, "org1", "Please log them.", SENT.plusSeconds(3600));
    reply.setId("c2");

    MessageThreadResponse response =
        mapper.toThread(thread, List.of(reply), MessageActor.Side.PATIENT);

    assertThat(response.messages())
        .extracting(MessageResponse::id, MessageResponse::senderType, MessageResponse::senderName)
        .containsExactly(
            tuple("c1", "patient", "Tony Stark"), tuple("c2", "practitioner", "Anika Patel"));
    assertThat(response.messages().getFirst().text()).isEqualTo(TEXT);
    assertThat(response.messages().getFirst().sentAt().toInstant()).isEqualTo(SENT);
    assertThat(response.messages().getFirst().readAt()).isNull();
  }

  @Test
  void longMessagesArePreviewedWithinTheLimit() {
    Communication thread = mapper.newThread(tony(), TONY, "org1", TOPIC, "a".repeat(300), SENT);
    thread.setId("c1");

    String preview =
        mapper.toSummary(thread, List.of(), MessageActor.Side.CARE_TEAM).lastMessagePreview();

    assertThat(preview).hasSize(CommunicationMapper.PREVIEW_LENGTH).endsWith("…");
  }

  @Test
  void aMessageWithoutTextMapsToNullText() {
    Communication thread = patientThread();
    thread.getPayload().clear();

    assertThat(mapper.toMessage(thread).text()).isNull();
  }

  private Communication patientThread() {
    Communication thread = mapper.newThread(tony(), TONY, "org1", TOPIC, TEXT, SENT);
    thread.setId("c1");
    return thread;
  }

  private static Patient tony() {
    Patient patient = new Patient();
    patient.setId("p1");
    patient.addName().setFamily("Stark").addGiven("Tony");
    return patient;
  }
}
