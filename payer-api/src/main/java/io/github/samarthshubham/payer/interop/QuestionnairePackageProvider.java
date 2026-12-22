package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.rest.annotation.Operation;
import ca.uhn.fhir.rest.annotation.OperationParam;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import io.github.samarthshubham.payer.service.NextQuestionService;
import io.github.samarthshubham.payer.service.QuestionnaireErrorService;
import io.github.samarthshubham.payer.service.QuestionnairePackageService;
import java.util.List;
import java.util.Objects;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.InstantType;
import org.hl7.fhir.r4.model.OperationOutcome;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.springframework.stereotype.Component;

@Component
public class QuestionnairePackageProvider implements IResourceProvider {

  public static final String OPERATION = "$questionnaire-package";
  public static final String NEXT_QUESTION = "$next-question";
  public static final String LOG_ERRORS = "$log-questionnaire-errors";

  private final QuestionnairePackageService questionnairePackages;
  private final NextQuestionService nextQuestions;
  private final QuestionnaireErrorService questionnaireErrors;

  public QuestionnairePackageProvider(
      QuestionnairePackageService questionnairePackages,
      NextQuestionService nextQuestions,
      QuestionnaireErrorService questionnaireErrors) {
    this.questionnairePackages = questionnairePackages;
    this.nextQuestions = nextQuestions;
    this.questionnaireErrors = questionnaireErrors;
  }

  @Override
  public Class<? extends IBaseResource> getResourceType() {
    return Questionnaire.class;
  }

  @Operation(
      name = OPERATION,
      idempotent = false,
      canonicalUrl = "http://hl7.org/fhir/us/davinci-dtr/OperationDefinition/questionnaire-package")
  public Parameters questionnairePackage(
      @OperationParam(name = "coverage", min = 1, max = 1) Coverage coverage,
      @OperationParam(name = "order") List<IBaseResource> orders,
      @OperationParam(name = "questionnaire") List<CanonicalType> questionnaires,
      @OperationParam(name = "context", max = 1) StringType context,
      @OperationParam(name = "changedsince", max = 1) InstantType changedSince,
      RequestDetails request) {
    if (coverage == null) {
      throw new InvalidRequestException("The coverage parameter is required");
    }
    if (!coverage.getIdElement().hasIdPart() || !coverage.getBeneficiary().hasReference()) {
      throw new InvalidRequestException("The coverage needs an id and a beneficiary");
    }
    List<Resource> orderResources = orders == null ? List.of() : orderResources(orders);
    List<String> canonicals =
        questionnaires == null
            ? List.of()
            : questionnaires.stream()
                .map(CanonicalType::getValue)
                .filter(Objects::nonNull)
                .toList();
    String contextId = context == null || context.isEmpty() ? null : context.getValue();
    if (orderResources.isEmpty() && canonicals.isEmpty() && contextId == null) {
      throw new InvalidRequestException("Send at least one order, questionnaire or context");
    }
    return questionnairePackages.questionnairePackages(
        coverage,
        orderResources,
        canonicals,
        contextId,
        changedSince == null ? null : changedSince.getValue(),
        request.getFhirServerBase());
  }

  @Operation(
      name = NEXT_QUESTION,
      idempotent = false,
      canonicalUrl = "http://hl7.org/fhir/uv/sdc/OperationDefinition/Questionnaire-next-question")
  public QuestionnaireResponse nextQuestion(
      @OperationParam(name = "questionnaire-response", min = 1, max = 1)
          QuestionnaireResponse response) {
    if (response == null) {
      throw new InvalidRequestException("The questionnaire-response parameter is required");
    }
    return nextQuestions.nextQuestion(response);
  }

  @Operation(
      name = LOG_ERRORS,
      idempotent = false,
      canonicalUrl =
          "http://hl7.org/fhir/us/davinci-dtr/OperationDefinition/log-questionnaire-errors")
  public OperationOutcome logQuestionnaireErrors(
      @OperationParam(name = "questionnaire", min = 1) List<CanonicalType> questionnaires,
      @OperationParam(name = "operationOutcome", min = 1) List<OperationOutcome> outcomes) {
    return questionnaireErrors.record(
        questionnaires == null
            ? List.of()
            : questionnaires.stream()
                .map(CanonicalType::getValue)
                .filter(Objects::nonNull)
                .toList(),
        outcomes == null ? List.of() : outcomes);
  }

  private static List<Resource> orderResources(List<IBaseResource> orders) {
    return orders.stream().map(Resource.class::cast).toList();
  }
}
