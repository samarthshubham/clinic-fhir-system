package io.github.samarthshubham.payer.support;

import static io.github.samarthshubham.payer.support.GoldenFhir.fixture;

import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemComponent;
import org.hl7.fhir.r4.model.Type;
import org.hl7.fhir.r4.model.ValueSet;

/** The seeded adaptive home oxygen form and answers to it. */
public final class HomeOxygenForm {

  public static final String URL = "http://praxishealthplan.example/fhir/Questionnaire/home-oxygen";
  public static final String INDICATIONS =
      "http://praxishealthplan.example/fhir/ValueSet/home-oxygen-indications";

  private HomeOxygenForm() {}

  public static void store(FhirClientStub payerHapi) {
    payerHapi.givenSearchResult(
        Questionnaire.class,
        FhirClientStub.bundleOf(
            fixture(
                Questionnaire.class, "terminology/questionnaires/questionnaire-home-oxygen.json"),
            fixture(
                Questionnaire.class,
                "terminology/questionnaires/questionnaire-home-oxygen-questions.json"),
            fixture(
                Questionnaire.class,
                "terminology/questionnaires/questionnaire-polysomnography.json")));
    payerHapi.givenSearchResult(
        Library.class,
        FhirClientStub.bundleOf(
            fixture(Library.class, "terminology/libraries/library-home-oxygen.json")));
    payerHapi.givenSearchResult(
        ValueSet.class,
        FhirClientStub.bundleOf(
            fixture(
                ValueSet.class, "terminology/valuesets/valueset-home-oxygen-indications.json")));
  }

  /** The response after its first section is answered, from the golden input. */
  public static QuestionnaireResponse answeredFirstSection() {
    return (QuestionnaireResponse)
        fixture(Parameters.class, "dtr/next-question-input.json")
            .getParameter("questionnaire-response")
            .getResource();
  }

  public static QuestionnaireResponse withRestingSaturation(int percent) {
    QuestionnaireResponse response = answeredFirstSection();
    answer(response, "qualifying-test", "resting-oxygen-saturation", new IntegerType(percent));
    return response;
  }

  public static Questionnaire form(QuestionnaireResponse response) {
    return (Questionnaire) response.getContained().getFirst();
  }

  public static QuestionnaireResponse answerPrescription(
      QuestionnaireResponse response, double litersPerMinute) {
    answer(response, "prescription", "oxygen-flow-rate", new DecimalType(litersPerMinute));
    return answer(response, "prescription", "portable-system", new BooleanType(true));
  }

  public static QuestionnaireResponse answerHighFlowTest(QuestionnaireResponse response) {
    answer(response, "high-flow-test", "high-flow-oxygen-saturation", new IntegerType(91));
    return answer(response, "high-flow-test", "high-flow-test-date", new DateType("2026-12-02"));
  }

  public static QuestionnaireResponse answer(
      QuestionnaireResponse response, String section, String question, Type... values) {
    QuestionnaireResponseItemComponent item =
        response.getItem().stream()
            .filter(i -> section.equals(i.getLinkId()))
            .findFirst()
            .orElseGet(() -> response.addItem().setLinkId(section));
    QuestionnaireResponseItemComponent answered =
        item.getItem().stream()
            .filter(i -> question.equals(i.getLinkId()))
            .findFirst()
            .orElseGet(() -> item.addItem().setLinkId(question));
    answered.getAnswer().clear();
    for (Type value : values) {
      answered.addAnswer().setValue(value);
    }
    return response;
  }
}
