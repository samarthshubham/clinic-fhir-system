package io.github.samarthshubham.clinic.service;

import static io.github.samarthshubham.clinic.support.FhirClientStub.bundleOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.samarthshubham.clinic.dto.MessageActor;
import io.github.samarthshubham.clinic.dto.MessageResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadResponse;
import io.github.samarthshubham.clinic.dto.MessageThreadSummary;
import io.github.samarthshubham.clinic.dto.NewThreadRequest;
import io.github.samarthshubham.clinic.dto.ReplyRequest;
import io.github.samarthshubham.clinic.exception.MessageRequestException;
import io.github.samarthshubham.clinic.exception.MessagingUnavailableException;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import io.github.samarthshubham.clinic.mapper.CommunicationMapper;
import io.github.samarthshubham.clinic.support.FhirClientStub;
import java.time.Instant;
import org.hl7.fhir.r4.model.Communication;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

class MessageServiceTest {

  private static final String TOPIC = "Home cuff reads higher in the mornings";
  private static final String TEXT =
      "My home cuff reads about 150 over 95 most mornings since the dose change.";
  private static final String CATEGORY_CRITERION =
      "category=http://praxis.clinic/fhir/CodeSystem/message-category|patient-message";
  private static final Instant SENT = Instant.parse("2026-12-01T08:30:00Z");
  private static final MessageActor TONY = MessageActor.patient("p1", "Tony Stark");
  private static final MessageActor PRIYA = MessageActor.patient("p2", "Priya Nair");
  private static final MessageActor DR_PATEL = MessageActor.careTeam("pr1", "Anika Patel");

  private final CommunicationMapper mapper = new CommunicationMapper();
  private final PatientService patientService = mock(PatientService.class);
  private FhirClientStub fhir;
  private MessageService service;

  @BeforeEach
  void setUp() {
    fhir = new FhirClientStub();
    service = new MessageService(fhir.client(), mapper, patientService, "org1");
    when(patientService.findPatient("p1")).thenReturn(tony());
    fhir.givenStored(new Organization(), "org1");
  }

  @Test
  void aPatientMessageFailsClearlyWhenTheClinicOrganizationIsMissing() {
    fhir = new FhirClientStub();
    service = new MessageService(fhir.client(), mapper, patientService, "org1");
    givenThread("c1", TONY);

    assertThatThrownBy(() -> service.startThread(TONY, new NewThreadRequest(null, TOPIC, TEXT)))
        .isInstanceOf(MessagingUnavailableException.class)
        .hasMessage("Messages to the care team cannot be sent because the clinic is not set up.");
    assertThatThrownBy(() -> service.reply(TONY, "c1", new ReplyRequest("Hello")))
        .isInstanceOf(MessagingUnavailableException.class);
    service.reply(DR_PATEL, "c1", new ReplyRequest("Care team replies go to the patient."));

    assertThat(fhir.created()).singleElement();
  }

  @Test
  void aPatientStartsAConversationAboutThemselfWhateverTheBodySays() {
    MessageThreadResponse response =
        service.startThread(TONY, new NewThreadRequest("p2", TOPIC, TEXT));

    Communication stored = (Communication) fhir.created().getFirst();
    assertThat(stored.getSubject().getReference()).isEqualTo("Patient/p1");
    assertThat(stored.getSender().getReference()).isEqualTo("Patient/p1");
    assertThat(stored.getRecipientFirstRep().getReference()).isEqualTo("Organization/org1");
    assertThat(response.id()).isEqualTo("1");
    assertThat(response.patientId()).isEqualTo("p1");
    assertThat(response.status()).isEqualTo("open");
    assertThat(response.messages()).singleElement().extracting("text").isEqualTo(TEXT);
  }

  @Test
  void theCareTeamStartsAConversationWithTheNamedPatient() {
    service.startThread(DR_PATEL, new NewThreadRequest("p1", TOPIC, TEXT));

    Communication stored = (Communication) fhir.created().getFirst();
    assertThat(stored.getSender().getReference()).isEqualTo("Practitioner/pr1");
    assertThat(stored.getRecipientFirstRep().getReference()).isEqualTo("Patient/p1");
  }

  @Test
  void theCareTeamMustNameThePatient() {
    assertThatThrownBy(() -> service.startThread(DR_PATEL, new NewThreadRequest(null, TOPIC, TEXT)))
        .isInstanceOf(MessageRequestException.class)
        .hasMessage("patientId is required");
    assertThat(fhir.created()).isEmpty();
  }

  @Test
  void aSenderWithoutAnIdInTheTokenCannotPost() {
    assertThatThrownBy(
            () ->
                service.startThread(
                    MessageActor.careTeam(null, "Alex Morgan"),
                    new NewThreadRequest("p1", TOPIC, TEXT)))
        .isInstanceOf(AccessDeniedException.class);
    verifyNoInteractions(patientService);
  }

  @Test
  void aReplyGoesIntoTheConversation() {
    givenThread("c1", TONY);

    MessageResponse reply = service.reply(DR_PATEL, "c1", new ReplyRequest("Please log them."));

    Communication stored = (Communication) fhir.created().getFirst();
    assertThat(stored.getInResponseToFirstRep().getReference()).isEqualTo("Communication/c1");
    assertThat(reply.senderType()).isEqualTo("practitioner");
    assertThat(reply.text()).isEqualTo("Please log them.");
    assertThat(fhir.updated()).isEmpty();
  }

  @Test
  void aNewPatientMessageReopensAResolvedConversation() {
    Communication thread = givenThread("c1", TONY);
    mapper.setThreadStatus(thread, CommunicationMapper.RESOLVED);
    fhir.givenStored(thread, "c1");

    service.reply(TONY, "c1", new ReplyRequest("It happened again today."));

    assertThat(mapper.threadStatus(fhir.stored(Communication.class, "c1"))).isEqualTo("open");
  }

  @Test
  void aCareTeamReplyLeavesAResolvedConversationResolved() {
    Communication thread = givenThread("c1", TONY);
    mapper.setThreadStatus(thread, CommunicationMapper.RESOLVED);
    fhir.givenStored(thread, "c1");

    service.reply(DR_PATEL, "c1", new ReplyRequest("Glad it settled."));

    assertThat(fhir.updated()).isEmpty();
  }

  @Test
  void aPatientCannotReachAnotherPatientsConversation() {
    givenThread("c1", TONY);

    assertThatThrownBy(() -> service.openThread(PRIYA, "c1"))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("Conversation with id 'c1' not found");
    assertThatThrownBy(() -> service.reply(PRIYA, "c1", new ReplyRequest("Hello")))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> service.listThreads(PRIYA, null, "p1"))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThat(fhir.created()).isEmpty();
    assertThat(fhir.updated()).isEmpty();
  }

  @Test
  void aReplyIdOrAnUnknownIdIsNotAConversation() {
    Communication thread = givenThread("c1", TONY);
    Communication reply = mapper.reply(thread, DR_PATEL, "org1", "Please log them.", SENT);
    fhir.givenStored(reply, "c2");

    assertThatThrownBy(() -> service.openThread(DR_PATEL, "c2"))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> service.resolve(DR_PATEL, "missing"))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThat(service.patientIdOfThread("c2")).isEmpty();
    assertThat(service.patientIdOfThread("missing")).isEmpty();
    assertThat(service.patientIdOfThread("c1")).contains("p1");
  }

  @Test
  void openingAConversationSetsReceivedOnlyOnTheReadersUnreadMessages() {
    Communication thread = givenThread("c1", TONY);
    Communication reply = mapper.reply(thread, DR_PATEL, "org1", "Please log them.", SENT);
    reply.setId("c2");
    fhir.givenSearchResult(Communication.class, bundleOf(thread, reply));

    MessageThreadResponse opened = service.openThread(DR_PATEL, "c1");

    assertThat(fhir.updated())
        .singleElement()
        .satisfies(updated -> assertThat(updated.getIdElement().getIdPart()).isEqualTo("c1"));
    assertThat(((Communication) fhir.updated().getFirst()).hasReceived()).isTrue();
    assertThat(opened.unreadCount()).isZero();
    assertThat(opened.messages().get(0).readAt()).isNotNull();
    assertThat(opened.messages().get(1).readAt()).isNull();
    assertThat(fhir.lastSearchCriteria(Communication.class))
        .contains(CATEGORY_CRITERION, "subject=Patient/p1");

    Communication received = fhir.stored(Communication.class, "c1");
    received.setId("c1");
    fhir.givenSearchResult(Communication.class, bundleOf(received, reply));
    fhir.updated().clear();
    service.openThread(DR_PATEL, "c1");

    assertThat(fhir.updated()).isEmpty();
  }

  @Test
  void resolvingMarksTheFirstMessageResolvedOnce() {
    givenThread("c1", TONY);

    MessageThreadResponse resolved = service.resolve(DR_PATEL, "c1");
    service.resolve(DR_PATEL, "c1");

    assertThat(resolved.status()).isEqualTo("resolved");
    assertThat(fhir.updated()).hasSize(1);
    assertThat(mapper.threadStatus(fhir.stored(Communication.class, "c1"))).isEqualTo("resolved");
  }

  @Test
  void patientsListOnlyTheirOwnConversationsNewestFirst() {
    Communication older = givenThread("c1", TONY);
    Communication newer =
        mapper.newThread(tony(), DR_PATEL, "org1", "Lab results", "Normal.", SENT.plusSeconds(60));
    newer.setId("c3");
    Communication reply =
        mapper.reply(older, DR_PATEL, "org1", "Please log them.", SENT.plusSeconds(30));
    reply.setId("c2");
    fhir.givenSearchResult(Communication.class, bundleOf(older, reply, newer));

    var page = service.listThreads(TONY, null, null);

    assertThat(fhir.lastSearchCriteria(Communication.class))
        .contains(CATEGORY_CRITERION, "subject=Patient/p1", "_count=100");
    assertThat(page.total()).isEqualTo(2);
    assertThat(page.items())
        .extracting(MessageThreadSummary::id, MessageThreadSummary::unreadCount)
        .containsExactly(tuple("c3", 1), tuple("c1", 1));
  }

  @Test
  void theCareTeamFiltersConversationsByStatusAndPatient() {
    Communication open = givenThread("c1", TONY);
    Communication resolved =
        mapper.newThread(tony(), TONY, "org1", "Refill", "Refill please.", SENT);
    resolved.setId("c3");
    mapper.setThreadStatus(resolved, CommunicationMapper.RESOLVED);
    fhir.givenSearchResult(Communication.class, bundleOf(open, resolved));

    assertThat(service.listThreads(DR_PATEL, "resolved", "p1").items())
        .extracting(MessageThreadSummary::id)
        .containsExactly("c3");
    assertThat(fhir.lastSearchCriteria(Communication.class)).contains("subject=Patient/p1");

    service.listThreads(DR_PATEL, null, null);
    assertThat(fhir.lastSearchCriteria(Communication.class))
        .noneMatch(criterion -> criterion.startsWith("subject="));
  }

  @Test
  void unreadCountCountsTheOtherSidesMessagesWithoutReceived() {
    Communication thread = givenThread("c1", TONY);
    Communication reply = mapper.reply(thread, DR_PATEL, "org1", "Please log them.", SENT);
    reply.setId("c2");
    Communication read = mapper.reply(thread, DR_PATEL, "org1", "Any update?", SENT);
    read.setId("c4");
    mapper.markReceived(read, SENT);
    fhir.givenSearchResult(Communication.class, bundleOf(thread, reply, read));

    assertThat(service.unreadCount(TONY).unreadCount()).isEqualTo(1);
    assertThat(fhir.lastSearchCriteria(Communication.class)).contains("subject=Patient/p1");
    assertThat(service.unreadCount(DR_PATEL).unreadCount()).isEqualTo(1);
  }

  private Communication givenThread(String id, MessageActor sender) {
    Communication thread = mapper.newThread(tony(), sender, "org1", TOPIC, TEXT, SENT);
    fhir.givenStored(thread, id);
    return thread;
  }

  private static Patient tony() {
    Patient patient = new Patient();
    patient.setId("p1");
    patient.addName().setFamily("Stark").addGiven("Tony");
    return patient;
  }
}
