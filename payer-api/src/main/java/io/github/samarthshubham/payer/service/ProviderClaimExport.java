package io.github.samarthshubham.payer.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class ProviderClaimExport {
  private static final String CARIN =
      "http://hl7.org/fhir/us/carin-bb/StructureDefinition/C4BB-ExplanationOfBenefit-";
  private static final String ADJUDICATION =
      "http://hl7.org/fhir/us/carin-bb/CodeSystem/C4BBAdjudicationDiscriminator";
  private static final Set<String> CLAIM_PROFILES =
      Set.of(
          "Outpatient-Institutional",
          "Inpatient-Institutional",
          "Oral",
          "Pharmacy",
          "Professional-NonClinician");
  private static final Set<String> NON_FINANCIAL_CATEGORIES =
      Set.of(
          "billingnetworkstatus",
          "renderingnetworkstatus",
          "benefitpaymentstatus",
          "adjustmentreason",
          "allowedunits",
          "rejectreason");
  private static final Set<String> FINANCIAL_FIELDS =
      Set.of(
          "benefitBalance", "unitPrice", "net", "amount", "estimatedCost", "factor", "processNote");

  private ProviderClaimExport() {}

  static boolean project(ObjectNode resource) {
    JsonNode profiles = resource.path("meta").path("profile");
    if (!(profiles instanceof ArrayNode profileList)) {
      return false;
    }
    List<String> allowed = new ArrayList<>();
    boolean priorAuthorization = "preauthorization".equals(resource.path("use").asText());
    for (JsonNode element : profileList) {
      String profile = element.asText().split("\\|", 2)[0];
      if (priorAuthorization && PdexPriorAuthorization.PROFILE.equals(profile)) {
        allowed.add(element.asText());
      } else if (!priorAuthorization && profile.startsWith(CARIN)) {
        String suffix = profile.substring(CARIN.length()).replaceFirst("-Basis$", "");
        if (CLAIM_PROFILES.contains(suffix)) {
          allowed.add(CARIN + suffix + "-Basis|2.2.0");
        }
      }
    }
    if (allowed.isEmpty()) {
      return false;
    }
    profileList.removeAll();
    allowed.forEach(profileList::add);
    resource.remove("text");
    if (resource.get("payment") instanceof ObjectNode payment) {
      JsonNode date = payment.get("date");
      resource.remove("payment");
      if (date != null) resource.putObject("payment").set("date", date);
    }
    if (!priorAuthorization) resource.remove("disposition");
    stripFinancialFields(resource, priorAuthorization);
    return true;
  }

  private static void stripFinancialFields(JsonNode node, boolean priorAuthorization) {
    if (node instanceof ObjectNode object) {
      JsonNode amount = object.get("amount");
      object.remove(FINANCIAL_FIELDS);
      if (priorAuthorization && amount != null) {
        object
            .putObject("amount")
            .putArray("extension")
            .addObject()
            .put("url", "http://hl7.org/fhir/StructureDefinition/data-absent-reason")
            .put("valueCode", "masked");
      }
      if (!priorAuthorization) {
        object.remove(List.of("total", "extension", "modifierExtension"));
      }
      if (!priorAuthorization && object.get("adjudication") instanceof ArrayNode adjudications) {
        ArrayNode retained = adjudications.arrayNode();
        for (JsonNode adjudication : adjudications) {
          for (JsonNode coding : adjudication.path("category").path("coding")) {
            if (ADJUDICATION.equals(coding.path("system").asText())
                && NON_FINANCIAL_CATEGORIES.contains(coding.path("code").asText())) {
              retained.add(adjudication);
              break;
            }
          }
        }
        object.remove("adjudication");
        if (!retained.isEmpty()) object.set("adjudication", retained);
      }
    }
    node.forEach(child -> stripFinancialFields(child, priorAuthorization));
  }
}
