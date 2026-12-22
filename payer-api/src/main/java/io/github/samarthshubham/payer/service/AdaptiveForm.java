package io.github.samarthshubham.payer.service;

import org.hl7.fhir.r4.model.Meta;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.UrlType;

/**
 * An adaptive Questionnaire has no items of its own; its {@code derivedFrom} names the
 * Questionnaire with all of its questions. A response carries the questions asked so far in a
 * contained Questionnaire derived from the adaptive one.
 */
final class AdaptiveForm {

  static final String ADAPTIVE =
      "http://hl7.org/fhir/uv/sdc/StructureDefinition/sdc-questionnaire-questionnaireAdaptive";
  static final String FORM_PROFILE =
      "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/dtr-questionnaire-adapt";
  static final String RESPONSE_PROFILE =
      "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/dtr-questionnaireresponse-adapt";
  private static final String FORM_SUFFIX = "-form";

  private AdaptiveForm() {}

  static boolean isAdaptive(Questionnaire questionnaire) {
    return questionnaire.hasExtension(ADAPTIVE);
  }

  static String questionSet(Questionnaire adaptive) {
    return adaptive.getDerivedFrom().getFirst().getValue();
  }

  static Questionnaire withEndpoint(Questionnaire questionnaire, String fhirBase) {
    if (!isAdaptive(questionnaire)) {
      return questionnaire;
    }
    Questionnaire copy = questionnaire.copy();
    copy.getExtensionByUrl(ADAPTIVE).setValue(new UrlType(fhirBase));
    return copy;
  }

  static void containEmptyForm(QuestionnaireResponse response, Questionnaire adaptive) {
    Questionnaire form = new Questionnaire();
    form.setId(adaptive.getIdElement().getIdPart() + FORM_SUFFIX);
    form.getMeta().addProfile(FORM_PROFILE);
    form.addExtension(adaptive.getExtensionByUrl(ADAPTIVE).copy());
    form.setUrl(adaptive.getUrl() + FORM_SUFFIX);
    form.setTitle(adaptive.getTitle());
    form.addDerivedFrom(CanonicalResources.canonical(adaptive));
    form.setStatus(adaptive.getStatus());
    adaptive.getSubjectType().forEach(type -> form.addSubjectType(type.getValue()));
    response.setMeta(new Meta().addProfile(RESPONSE_PROFILE));
    response.addContained(form);
    response.setQuestionnaire("#" + form.getId());
  }

  static Questionnaire containedForm(QuestionnaireResponse response) {
    return response.getContained().stream()
        .filter(Questionnaire.class::isInstance)
        .map(Questionnaire.class::cast)
        .filter(form -> ("#" + bareId(form)).equals(response.getQuestionnaire()))
        .findFirst()
        .orElse(null);
  }

  private static String bareId(Questionnaire form) {
    String id = form.getIdElement().getIdPart();
    return id != null && id.startsWith("#") ? id.substring(1) : id;
  }
}
