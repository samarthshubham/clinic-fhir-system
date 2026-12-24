package io.github.samarthshubham.clinic.service.dtr;

import ca.uhn.fhir.context.FhirContext;
import io.github.samarthshubham.clinic.client.DtrPackage;
import io.github.samarthshubham.clinic.support.GoldenFhir;
import java.util.Arrays;
import java.util.List;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Library;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.ValueSet;

public final class DtrFixtures {

  public static final String MRI_CANONICAL =
      "http://praxishealthplan.example/fhir/Questionnaire/mri-lumbar-spine";

  private DtrFixtures() {}

  public static <T extends Resource> T parse(Class<T> type, String fixture) {
    return FhirContext.forR4Cached().newJsonParser().parseResource(type, GoldenFhir.read(fixture));
  }

  /**
   * The MRI package as payer-api sends it: the form, an empty response, its ValueSet and Library.
   */
  public static DtrPackage mriPackage() {
    QuestionnaireResponse empty = new QuestionnaireResponse();
    empty.setQuestionnaire(MRI_CANONICAL);
    empty.setStatus(QuestionnaireResponse.QuestionnaireResponseStatus.INPROGRESS);
    empty.addExtension(
        "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/intendedUse",
        new CodeableConcept(
            new Coding(
                "http://hl7.org/fhir/us/davinci-crd/CodeSystem/coverage-information-codes",
                "withpa",
                "Include in prior authorization")));
    return new DtrPackage(
        parse(
            Questionnaire.class, "terminology/questionnaires/questionnaire-mri-lumbar-spine.json"),
        empty,
        List.of(
            parse(ValueSet.class, "terminology/valuesets/valueset-lumbar-spine-indications.json")),
        List.of(parse(Library.class, "terminology/libraries/library-mri-lumbar-spine.json")));
  }

  /** A form's package as payer-api sends it, with an empty response. */
  public static DtrPackage formPackage(String form, String... valueSets) {
    Questionnaire questionnaire =
        parse(Questionnaire.class, "terminology/questionnaires/questionnaire-" + form + ".json");
    QuestionnaireResponse empty = new QuestionnaireResponse();
    empty.setQuestionnaire(questionnaire.getUrl());
    empty.setStatus(QuestionnaireResponse.QuestionnaireResponseStatus.INPROGRESS);
    return new DtrPackage(
        questionnaire,
        empty,
        Arrays.stream(valueSets)
            .map(name -> parse(ValueSet.class, "terminology/valuesets/valueset-" + name + ".json"))
            .toList(),
        List.of(parse(Library.class, "terminology/libraries/library-" + form + ".json")));
  }

  public static DtrPackage echocardiogramPackage() {
    return formPackage("echocardiogram", "echocardiogram-indications");
  }

  public static DtrPackage polysomnographyPackage() {
    return formPackage("polysomnography", "sleep-study-comorbidities", "body-height-units");
  }

  public static QuestionnaireResponse mriPrefilled() {
    return parse(QuestionnaireResponse.class, "dtr/qr-mri-prefilled.json");
  }
}
