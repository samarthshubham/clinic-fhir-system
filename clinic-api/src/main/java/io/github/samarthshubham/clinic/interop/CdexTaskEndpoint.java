package io.github.samarthshubham.clinic.interop;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.parser.DataFormatException;
import ca.uhn.fhir.parser.StrictErrorHandler;
import io.github.samarthshubham.clinic.service.pas.CdexTaskService;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Task;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CdexTaskEndpoint {

  static final String FHIR_JSON = "application/fhir+json";
  static final String AUDIT_TASK = CdexTaskEndpoint.class.getName() + ".task";

  private final FhirContext fhir;
  private final CdexTaskService tasks;

  public CdexTaskEndpoint(FhirContext fhir, CdexTaskService tasks) {
    this.fhir = fhir;
    this.tasks = tasks;
  }

  @PostMapping(path = CdexSecurity.PATH, consumes = FHIR_JSON, produces = FHIR_JSON)
  public ResponseEntity<String> create(
      @RequestBody(required = false) String body, HttpServletRequest request) {
    if (body == null || body.isBlank()) {
      return error(
          HttpStatus.BAD_REQUEST, OperationOutcome.IssueType.INVALID, "A FHIR Task is required.");
    }
    try {
      var parser = fhir.newJsonParser().setParserErrorHandler(new StrictErrorHandler());
      var task = parser.parseResource(Task.class, body);
      var stored = tasks.receive(task);
      request.setAttribute(AUDIT_TASK, stored.reference());
      return ResponseEntity.status(stored.created() ? HttpStatus.CREATED : HttpStatus.OK)
          .location(URI.create(stored.reference()))
          .build();
    } catch (DataFormatException e) {
      return error(
          HttpStatus.BAD_REQUEST, OperationOutcome.IssueType.INVALID, "A FHIR Task is required.");
    } catch (CdexTaskService.InvalidTaskException e) {
      return error(
          HttpStatus.UNPROCESSABLE_ENTITY, OperationOutcome.IssueType.BUSINESSRULE, e.getMessage());
    } catch (ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException e) {
      return error(
          HttpStatus.SERVICE_UNAVAILABLE,
          OperationOutcome.IssueType.TRANSIENT,
          "The clinic could not store the document request.");
    }
  }

  private ResponseEntity<String> error(
      HttpStatus status, OperationOutcome.IssueType code, String message) {
    return ResponseEntity.status(status).body(outcome(fhir, code, message));
  }

  static String outcome(FhirContext fhir, OperationOutcome.IssueType code, String message) {
    var outcome = new OperationOutcome();
    outcome
        .addIssue()
        .setSeverity(OperationOutcome.IssueSeverity.ERROR)
        .setCode(code)
        .setDiagnostics(message);
    return fhir.newJsonParser().encodeResourceToString(outcome);
  }
}
