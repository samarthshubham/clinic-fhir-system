package io.github.samarthshubham.clinic.exception;

import ca.uhn.fhir.rest.client.exceptions.FhirClientConnectionException;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import io.github.samarthshubham.clinic.client.PayerApiException;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

  @ExceptionHandler(ResourceNotFoundException.class)
  public ResponseEntity<ErrorResponse> handleNotFound(ResourceNotFoundException ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(new ErrorResponse(404, ex.getMessage()));
  }

  @ExceptionHandler(ReferenceValidationException.class)
  public ResponseEntity<ErrorResponse> handleReferenceValidation(ReferenceValidationException ex) {
    return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
        .body(new ErrorResponse(422, ex.getMessage()));
  }

  @ExceptionHandler(DocumentationNotFoundException.class)
  public ResponseEntity<ErrorResponse> handleDocumentationNotFound(
      DocumentationNotFoundException ex) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND)
        .body(new ErrorResponse(404, ex.getMessage()));
  }

  @ExceptionHandler(DocumentationValidationException.class)
  public ResponseEntity<ErrorResponse> handleDocumentationValidation(
      DocumentationValidationException ex) {
    return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
        .body(new ErrorResponse(422, ex.getMessage()));
  }

  @ExceptionHandler(DocumentationConflictException.class)
  public ResponseEntity<ErrorResponse> handleDocumentationConflict(
      DocumentationConflictException ex) {
    return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponse(409, ex.getMessage()));
  }

  @ExceptionHandler(StatusTransitionException.class)
  public ResponseEntity<ErrorResponse> handleStatusTransition(StatusTransitionException ex) {
    return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
        .body(new ErrorResponse(422, ex.getMessage()));
  }

  @ExceptionHandler(InvalidDateRangeException.class)
  public ResponseEntity<ErrorResponse> handleInvalidDateRange(InvalidDateRangeException ex) {
    return ResponseEntity.badRequest().body(new ErrorResponse(400, ex.getMessage()));
  }

  @ExceptionHandler(MessageRequestException.class)
  public ResponseEntity<ErrorResponse> handleMessageRequest(MessageRequestException ex) {
    return ResponseEntity.badRequest().body(new ErrorResponse(400, ex.getMessage()));
  }

  @ExceptionHandler(PasRequestException.class)
  public ResponseEntity<ErrorResponse> handlePasRequest(PasRequestException ex) {
    return ResponseEntity.badRequest().body(new ErrorResponse(400, ex.getMessage()));
  }

  @ExceptionHandler({
    PasSubmissionUnavailableException.class,
    FormularyUnavailableException.class,
    InsuranceUnavailableException.class,
    ProviderImportUnavailableException.class,
    MessagingUnavailableException.class
  })
  public ResponseEntity<ErrorResponse> handlePayerUnavailable(RuntimeException ex) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(new ErrorResponse(503, ex.getMessage()));
  }

  @ExceptionHandler(PayerApiException.class)
  public ResponseEntity<ErrorResponse> handlePayerApi(PayerApiException ex) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(
            new ErrorResponse(
                503,
                "The payer could not be reached, so the documentation form is unavailable. Try"
                    + " again later."));
  }

  @ExceptionHandler(UnauthorizedWebhookException.class)
  public ResponseEntity<ErrorResponse> handleUnauthorizedWebhook(UnauthorizedWebhookException ex) {
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
        .body(new ErrorResponse(401, ex.getMessage()));
  }

  @ExceptionHandler(AuthenticationException.class)
  public ResponseEntity<ErrorResponse> handleAuthentication(AuthenticationException ex) {
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
        .body(new ErrorResponse(401, ex.getMessage()));
  }

  @ExceptionHandler(FhirClientConnectionException.class)
  public ResponseEntity<ErrorResponse> handleFhirConnectionError(FhirClientConnectionException ex) {
    log.error("FHIR server unreachable", ex);
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(new ErrorResponse(503, "The FHIR server is unavailable. Try again later."));
  }

  @ExceptionHandler(BaseServerResponseException.class)
  public ResponseEntity<ErrorResponse> handleFhirError(BaseServerResponseException ex) {
    log.error("FHIR server returned HTTP {}", ex.getStatusCode(), ex);
    return switch (ex.getStatusCode()) {
      case 400, 404, 409, 410, 412, 422 -> {
        int status = ex.getStatusCode();
        yield ResponseEntity.status(status)
            .body(new ErrorResponse(status, clientMessageFor(status)));
      }
      default ->
          ResponseEntity.status(HttpStatus.BAD_GATEWAY)
              .body(new ErrorResponse(502, "The FHIR server could not complete the request."));
    };
  }

  private static String clientMessageFor(int status) {
    return switch (status) {
      case 404, 410 -> "The requested resource was not found.";
      case 409, 412 -> "The request conflicts with the current state of the resource.";
      default -> "The request was rejected by the FHIR server.";
    };
  }

  @ExceptionHandler(AccessDeniedException.class)
  public ResponseEntity<ErrorResponse> handleAccessDenied(AccessDeniedException ex) {
    return ResponseEntity.status(HttpStatus.FORBIDDEN)
        .body(new ErrorResponse(403, "Access denied"));
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<ErrorResponse> handleUnreadableBody(HttpMessageNotReadableException ex) {
    return ResponseEntity.badRequest().body(new ErrorResponse(400, "Malformed request body"));
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex) {
    if (ex instanceof org.springframework.web.ErrorResponse frameworkError) {
      HttpStatus status = HttpStatus.valueOf(frameworkError.getStatusCode().value());
      return ResponseEntity.status(status)
          .headers(frameworkError.getHeaders())
          .body(new ErrorResponse(status.value(), status.getReasonPhrase()));
    }
    log.error("Unhandled exception", ex);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(new ErrorResponse(500, "Something went wrong. Try again later."));
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
    String message =
        ex.getBindingResult().getFieldErrors().stream()
            .map(FieldError::getDefaultMessage)
            .collect(Collectors.joining(", "));
    return ResponseEntity.badRequest().body(new ErrorResponse(400, message));
  }

  @ExceptionHandler(HandlerMethodValidationException.class)
  public ResponseEntity<ErrorResponse> handleParameterValidation(
      HandlerMethodValidationException ex) {
    String message =
        ex.getParameterValidationResults().stream()
            .flatMap(
                result ->
                    result.getResolvableErrors().stream()
                        .map(
                            error ->
                                result instanceof ParameterErrors
                                    ? error.getDefaultMessage()
                                    : result.getMethodParameter().getParameterName()
                                        + " "
                                        + error.getDefaultMessage()))
            .collect(Collectors.joining(", "));
    return ResponseEntity.badRequest().body(new ErrorResponse(400, message));
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
    return ResponseEntity.badRequest()
        .body(new ErrorResponse(400, "Invalid value for parameter '" + ex.getName() + "'"));
  }

  @ExceptionHandler(MissingServletRequestParameterException.class)
  public ResponseEntity<ErrorResponse> handleMissingParameter(
      MissingServletRequestParameterException ex) {
    return ResponseEntity.badRequest()
        .body(new ErrorResponse(400, "Missing required parameter '" + ex.getParameterName() + "'"));
  }
}
