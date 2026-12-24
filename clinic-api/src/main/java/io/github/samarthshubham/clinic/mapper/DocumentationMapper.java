package io.github.samarthshubham.clinic.mapper;

import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import ca.uhn.fhir.parser.DataFormatException;
import io.github.samarthshubham.clinic.client.DtrPackage;
import io.github.samarthshubham.clinic.dto.DocumentationAnswer;
import io.github.samarthshubham.clinic.dto.DocumentationAttachment;
import io.github.samarthshubham.clinic.dto.DocumentationCoding;
import io.github.samarthshubham.clinic.dto.DocumentationContext;
import io.github.samarthshubham.clinic.dto.DocumentationEnableWhen;
import io.github.samarthshubham.clinic.dto.DocumentationItem;
import io.github.samarthshubham.clinic.dto.DocumentationOption;
import io.github.samarthshubham.clinic.dto.DocumentationQuantity;
import io.github.samarthshubham.clinic.dto.DocumentationReference;
import io.github.samarthshubham.clinic.dto.DocumentationResponse;
import io.github.samarthshubham.clinic.dto.DocumentationValue;
import io.github.samarthshubham.clinic.exception.DocumentationValidationException;
import io.github.samarthshubham.clinic.service.dtr.DtrFormState;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TimeZone;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Attachment;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.DecimalType;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.InstantType;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Questionnaire;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemComponent;
import org.hl7.fhir.r4.model.Questionnaire.QuestionnaireItemType;
import org.hl7.fhir.r4.model.QuestionnaireResponse;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemAnswerComponent;
import org.hl7.fhir.r4.model.QuestionnaireResponse.QuestionnaireResponseItemComponent;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Signature;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Type;
import org.hl7.fhir.r4.model.ValueSet;
import org.springframework.stereotype.Component;

@Component
public class DocumentationMapper {

  private static final String DTR = "http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/";
  public static final String QUESTIONNAIRE_RESPONSE_PROFILE = DTR + "dtr-questionnaireresponse";
  public static final String QR_COVERAGE = DTR + "qr-coverage";
  public static final String QR_CONTEXT = DTR + "qr-context";
  public static final String INTENDED_USE = DTR + "intendedUse";
  public static final String INFORMATION_ORIGIN = DTR + "information-origin";
  public static final String AUTO_CLIENT = "auto-client";
  public static final String OVERRIDE = "override";
  public static final String MANUAL = "manual";
  private static final Set<String> PREFILLED_ORIGINS = Set.of(AUTO_CLIENT, "auto-server");
  private static final String COVERAGE_INFORMATION_CODES =
      "http://hl7.org/fhir/us/davinci-crd/CodeSystem/coverage-information-codes";
  private static final String CORE = "http://hl7.org/fhir/StructureDefinition/";
  public static final String SIGNATURE_REQUIRED = CORE + "questionnaire-signatureRequired";
  public static final String RESPONSE_SIGNATURE = CORE + "questionnaireresponse-signature";
  public static final String TERMINOLOGY_SERVER = CORE + "preferredTerminologyServer";
  public static final String UNIT_VALUE_SET = CORE + "questionnaire-unitValueSet";
  private static final String UNIT_OPTION = CORE + "questionnaire-unitOption";
  private static final String HIDDEN = CORE + "questionnaire-hidden";
  private static final String MIME_TYPE = CORE + "mimeType";
  private static final String REFERENCE_RESOURCE = CORE + "questionnaire-referenceResource";
  private static final String RENDERING_XHTML = CORE + "rendering-xhtml";
  private static final String OPTION_EXCLUSIVE = CORE + "questionnaire-optionExclusive";
  private static final String SDC = "http://hl7.org/fhir/uv/sdc/StructureDefinition/";
  private static final String CALCULATED_EXPRESSION =
      SDC + "sdc-questionnaire-calculatedExpression";
  private static final String LOOKUP_QUESTIONNAIRE = SDC + "sdc-questionnaire-lookupQuestionnaire";
  static final int MAX_ATTACHMENT_BYTES = 1024 * 1024;

  public DocumentationResponse toResponse(
      String serviceRequestId, DtrPackage questionnairePackage, QuestionnaireResponse response) {
    return toResponse(serviceRequestId, questionnairePackage, response, DtrFormState.NONE);
  }

  public DocumentationResponse toResponse(
      String serviceRequestId,
      DtrPackage questionnairePackage,
      QuestionnaireResponse response,
      DtrFormState state) {
    Questionnaire questionnaire = questionnairePackage.questionnaire();
    Extension signature = response.getExtensionByUrl(RESPONSE_SIGNATURE);
    return new DocumentationResponse(
        serviceRequestId,
        response.getIdElement().getIdPart(),
        questionnaire.getUrl(),
        questionnaire.hasTitle() ? questionnaire.getTitle() : questionnaire.getName(),
        response.hasStatus() ? response.getStatus().toCode() : null,
        signatureRequired(questionnaire) != null,
        signature != null && signature.getValue() instanceof Signature value && value.hasWhen()
            ? value.getWhenElement().getValueAsString()
            : null,
        items(
            questionnaire.getItem(),
            answersByLinkId(response),
            valueSets(questionnairePackage),
            state));
  }

  /** The signature type the form asks for, or null when it needs no signature. */
  public static CodeableConcept signatureRequired(Questionnaire questionnaire) {
    Extension required = questionnaire.getExtensionByUrl(SIGNATURE_REQUIRED);
    return required != null && required.getValue() instanceof CodeableConcept type ? type : null;
  }

  /** Signs the response as the practitioner, with the signature type the form asks for. */
  public static void sign(
      QuestionnaireResponse response, CodeableConcept type, String practitionerId, Date when) {
    Signature signature = new Signature();
    type.getCoding().forEach(coding -> signature.addType(coding.copy()));
    signature.setWhenElement(
        new InstantType(when, TemporalPrecisionEnum.SECOND, TimeZone.getTimeZone("UTC")));
    signature.setWho(new Reference("Practitioner/" + practitionerId));
    response.addExtension(RESPONSE_SIGNATURE, signature);
  }

  /**
   * Starts the response stored for an order: the DTR profile, the order and Coverage it documents,
   * and the payer's intended use from the package (PA by default). Items are added by the caller.
   */
  public QuestionnaireResponse toFhir(
      String serviceRequestId,
      String patientId,
      String coverageId,
      String authorPractitionerId,
      DtrPackage questionnairePackage,
      QuestionnaireResponse.QuestionnaireResponseStatus status,
      Date authored) {
    Questionnaire questionnaire = questionnairePackage.questionnaire();
    QuestionnaireResponse response = new QuestionnaireResponse();
    response.getMeta().addProfile(QUESTIONNAIRE_RESPONSE_PROFILE);
    response.addExtension(QR_COVERAGE, new Reference("Coverage/" + coverageId));
    intendedUse(questionnairePackage.response()).forEach(response::addExtension);
    response.addExtension(QR_CONTEXT, new Reference("ServiceRequest/" + serviceRequestId));
    response.setQuestionnaire(canonical(questionnaire));
    response.setStatus(status);
    response.setSubject(new Reference("Patient/" + patientId));
    response.setAuthoredElement(
        new DateTimeType(authored, TemporalPrecisionEnum.SECOND, TimeZone.getTimeZone("UTC")));
    if (authorPractitionerId != null) {
      response.setAuthor(new Reference("Practitioner/" + authorPractitionerId));
    }
    return response;
  }

  public static String canonical(Questionnaire questionnaire) {
    return questionnaire.hasVersion()
        ? questionnaire.getUrl() + "|" + questionnaire.getVersion()
        : questionnaire.getUrl();
  }

  /** The FHIR answer value for a DTO value, checked against the question's type and options. */
  public Type toAnswerValue(
      QuestionnaireItemComponent question,
      DocumentationValue value,
      DtrPackage questionnairePackage) {
    String linkId = question.getLinkId();
    long given =
        Stream.of(
                value.valueString(),
                value.valueInteger(),
                value.valueDecimal(),
                value.valueBoolean(),
                value.valueDate(),
                value.valueDateTime(),
                value.valueCoding(),
                value.valueQuantity(),
                value.valueReference(),
                value.valueAttachment())
            .filter(Objects::nonNull)
            .count();
    if (given != 1) {
      throw new DocumentationValidationException(
          "Each answer to '" + linkId + "' needs exactly one value");
    }
    QuestionnaireItemType type = question.getType();
    try {
      Type answer =
          switch (type) {
            case BOOLEAN ->
                value.valueBoolean() == null ? null : new BooleanType(value.valueBoolean());
            case INTEGER ->
                value.valueInteger() == null ? null : new IntegerType(value.valueInteger());
            case DECIMAL ->
                value.valueDecimal() != null
                    ? new DecimalType(value.valueDecimal())
                    : value.valueInteger() != null ? new DecimalType(value.valueInteger()) : null;
            case DATE -> value.valueDate() == null ? null : new DateType(value.valueDate());
            case DATETIME ->
                value.valueDateTime() == null ? null : new DateTimeType(value.valueDateTime());
            case STRING, TEXT -> text(value);
            case CHOICE ->
                value.valueCoding() != null
                    ? option(question, value.valueCoding(), questionnairePackage)
                    : value.valueReference() != null
                        ? referenceOption(question, value.valueReference())
                        : null;
            case OPENCHOICE ->
                value.valueCoding() != null
                    ? option(question, value.valueCoding(), questionnairePackage)
                    : text(value);
            case QUANTITY ->
                value.valueQuantity() == null
                    ? null
                    : quantity(question, value.valueQuantity(), questionnairePackage);
            case REFERENCE ->
                value.valueReference() == null ? null : reference(value.valueReference());
            case ATTACHMENT ->
                value.valueAttachment() == null
                    ? null
                    : attachment(question, value.valueAttachment());
            default ->
                throw new DocumentationValidationException(
                    "Item '" + linkId + "' of type " + type.toCode() + " takes no answers");
          };
      if (answer == null) {
        throw new DocumentationValidationException(
            "The answer to '" + linkId + "' must be a " + type.toCode() + " value");
      }
      return answer;
    } catch (DataFormatException | IllegalArgumentException e) {
      throw new DocumentationValidationException(
          "The answer to '" + linkId + "' is not a valid " + type.toCode() + " value");
    }
  }

  /**
   * Response items in form order for the answered questions; groups without answers are left out.
   */
  public static List<QuestionnaireResponseItemComponent> responseItems(
      List<QuestionnaireItemComponent> items,
      Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers) {
    List<QuestionnaireResponseItemComponent> result = new ArrayList<>();
    for (QuestionnaireItemComponent item : items) {
      QuestionnaireResponseItemComponent responseItem =
          new QuestionnaireResponseItemComponent()
              .setLinkId(item.getLinkId())
              .setText(item.getText());
      if (item.getType() == QuestionnaireItemType.GROUP) {
        responseItem.setItem(responseItems(item.getItem(), answers));
        if (responseItem.hasItem()) {
          result.add(responseItem);
        }
      } else if (item.getType() != QuestionnaireItemType.DISPLAY
          && !answers.getOrDefault(item.getLinkId(), List.of()).isEmpty()) {
        answers.get(item.getLinkId()).forEach(answer -> responseItem.addAnswer(answer.copy()));
        result.add(responseItem);
      }
    }
    return result;
  }

  public static Map<String, List<QuestionnaireResponseItemAnswerComponent>> answersByLinkId(
      QuestionnaireResponse response) {
    Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers = new HashMap<>();
    addAnswers(response.getItem(), answers);
    return answers;
  }

  public static String origin(QuestionnaireResponseItemAnswerComponent answer) {
    Extension origin = answer.getExtensionByUrl(INFORMATION_ORIGIN);
    Extension source = origin == null ? null : origin.getExtensionByUrl("source");
    return source == null || source.getValue() == null ? null : source.getValue().primitiveValue();
  }

  public static Extension origin(String source, String authorPractitionerId) {
    Extension origin = new Extension(INFORMATION_ORIGIN);
    origin.addExtension("source", new CodeType(source));
    if (authorPractitionerId != null) {
      origin
          .addExtension()
          .setUrl("author")
          .addExtension("practitioner", new Reference("Practitioner/" + authorPractitionerId));
    }
    return origin;
  }

  private static void addAnswers(
      List<QuestionnaireResponseItemComponent> items,
      Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers) {
    for (QuestionnaireResponseItemComponent item : items) {
      if (item.hasAnswer()) {
        answers.computeIfAbsent(item.getLinkId(), k -> new ArrayList<>()).addAll(item.getAnswer());
      }
      addAnswers(item.getItem(), answers);
    }
  }

  private static List<Extension> intendedUse(QuestionnaireResponse packageResponse) {
    List<Extension> fromPayer =
        packageResponse == null ? List.of() : packageResponse.getExtensionsByUrl(INTENDED_USE);
    if (!fromPayer.isEmpty()) {
      return fromPayer.stream().map(Extension::copy).toList();
    }
    return List.of(
        new Extension(
            INTENDED_USE,
            new CodeableConcept(
                new Coding(
                    COVERAGE_INFORMATION_CODES, "withpa", "Include in prior authorization"))));
  }

  private static Type text(DocumentationValue value) {
    if (value.valueString() == null) {
      return null;
    }
    if (value.valueString().isBlank()) {
      throw new IllegalArgumentException("Blank text");
    }
    return new StringType(value.valueString());
  }

  private static Reference reference(DocumentationReference value) {
    if (value.reference() == null || value.reference().isBlank()) {
      throw new IllegalArgumentException("Blank reference");
    }
    return new Reference(value.reference()).setDisplay(value.display());
  }

  private static Reference referenceOption(
      QuestionnaireItemComponent question, DocumentationReference value) {
    return question.getAnswerOption().stream()
        .map(Questionnaire.QuestionnaireItemAnswerOptionComponent::getValue)
        .filter(Reference.class::isInstance)
        .map(Reference.class::cast)
        .filter(option -> option.getReference().equals(value.reference()))
        .findFirst()
        .map(Reference::copy)
        .orElseThrow(
            () ->
                new DocumentationValidationException(
                    "'"
                        + value.reference()
                        + "' is not an answer option of '"
                        + question.getLinkId()
                        + "'"));
  }

  private Quantity quantity(
      QuestionnaireItemComponent question,
      DocumentationQuantity value,
      DtrPackage questionnairePackage) {
    if (value.value() == null) {
      return null;
    }
    List<DocumentationCoding> units = unitOptions(question, valueSets(questionnairePackage));
    Quantity quantity = new Quantity().setValue(value.value());
    if (units.isEmpty()) {
      return quantity.setUnit(value.unit()).setSystem(value.system()).setCode(value.code());
    }
    DocumentationCoding unit =
        units.stream()
            .filter(
                option ->
                    Objects.equals(option.system(), value.system())
                        && Objects.equals(option.code(), value.code()))
            .findFirst()
            .orElseThrow(
                () ->
                    new DocumentationValidationException(
                        "'" + value.code() + "' is not a unit of '" + question.getLinkId() + "'"));
    return quantity
        .setUnit(unit.display() != null ? unit.display() : unit.code())
        .setSystem(unit.system())
        .setCode(unit.code());
  }

  private static Attachment attachment(
      QuestionnaireItemComponent question, DocumentationAttachment value) {
    String linkId = question.getLinkId();
    List<String> mimeTypes = mimeTypes(question);
    if (value.contentType() == null
        || (!mimeTypes.isEmpty() && !mimeTypes.contains(value.contentType()))) {
      throw new DocumentationValidationException(
          "The file for '" + linkId + "' must be one of " + String.join(", ", mimeTypes));
    }
    byte[] data;
    try {
      data = Base64.getDecoder().decode(value.data() == null ? "" : value.data());
    } catch (IllegalArgumentException e) {
      throw new DocumentationValidationException("The file for '" + linkId + "' is not base64");
    }
    if (data.length == 0) {
      throw new DocumentationValidationException("The file for '" + linkId + "' is empty");
    }
    if (data.length > MAX_ATTACHMENT_BYTES) {
      throw new DocumentationValidationException(
          "The file for '" + linkId + "' is larger than 1 MB");
    }
    return new Attachment()
        .setContentType(value.contentType())
        .setData(data)
        .setTitle(value.title())
        .setSize(data.length);
  }

  private Coding option(
      QuestionnaireItemComponent question,
      DocumentationCoding coding,
      DtrPackage questionnairePackage) {
    return optionValues(question, valueSets(questionnairePackage)).stream()
        .map(DocumentationValue::valueCoding)
        .filter(Objects::nonNull)
        .filter(
            option ->
                Objects.equals(option.system(), coding.system())
                    && Objects.equals(option.code(), coding.code()))
        .findFirst()
        .map(option -> new Coding(option.system(), option.code(), option.display()))
        .orElseThrow(
            () ->
                new DocumentationValidationException(
                    "'"
                        + coding.code()
                        + "' is not an answer option of '"
                        + question.getLinkId()
                        + "'"));
  }

  private List<DocumentationItem> items(
      List<QuestionnaireItemComponent> questions,
      Map<String, List<QuestionnaireResponseItemAnswerComponent>> answers,
      Map<String, ValueSet> valueSets,
      DtrFormState state) {
    return questions.stream()
        .map(
            question -> {
              String linkId = question.getLinkId();
              Extension textXhtml = question.getTextElement().getExtensionByUrl(RENDERING_XHTML);
              Extension lookup = question.getExtensionByUrl(LOOKUP_QUESTIONNAIRE);
              return new DocumentationItem(
                  linkId,
                  question.getPrefix(),
                  question.getText(),
                  textXhtml == null ? null : textXhtml.getValue().primitiveValue(),
                  question.hasType() ? question.getType().toCode() : null,
                  question.getRequired(),
                  question.getRepeats(),
                  question.getReadOnly(),
                  flag(question, HIDDEN),
                  question.hasExtension(CALCULATED_EXPRESSION),
                  options(question, valueSets, state.candidates().getOrDefault(linkId, List.of())),
                  enableWhen(question),
                  question.hasEnableBehavior() ? question.getEnableBehavior().toCode() : null,
                  state.enabledByExpression().get(linkId),
                  mimeTypes(question),
                  unitOptions(question, valueSets),
                  question.getExtensionsByUrl(REFERENCE_RESOURCE).stream()
                      .map(extension -> extension.getValue().primitiveValue())
                      .toList(),
                  lookup == null ? null : lookup.getValue().primitiveValue(),
                  state.contexts().getOrDefault(linkId, List.of()).stream()
                      .map(context -> new DocumentationContext(context.label(), context.values()))
                      .toList(),
                  answers.getOrDefault(linkId, List.of()).stream()
                      .map(
                          answer ->
                              new DocumentationAnswer(
                                  toValue(answer.getValue()),
                                  PREFILLED_ORIGINS.contains(origin(answer))))
                      .toList(),
                  items(question.getItem(), answers, valueSets, state));
            })
        .toList();
  }

  private static boolean flag(QuestionnaireItemComponent question, String url) {
    Extension extension = question.getExtensionByUrl(url);
    return extension != null
        && extension.getValue() instanceof BooleanType value
        && value.booleanValue();
  }

  private static List<String> mimeTypes(QuestionnaireItemComponent question) {
    return question.getExtensionsByUrl(MIME_TYPE).stream()
        .map(extension -> extension.getValue().primitiveValue())
        .toList();
  }

  private static List<DocumentationCoding> unitOptions(
      QuestionnaireItemComponent question, Map<String, ValueSet> valueSets) {
    List<DocumentationCoding> options =
        question.getExtensionsByUrl(UNIT_OPTION).stream()
            .map(Extension::getValue)
            .filter(Coding.class::isInstance)
            .map(Coding.class::cast)
            .map(c -> new DocumentationCoding(c.getSystem(), c.getCode(), c.getDisplay()))
            .toList();
    Extension unitValueSet = question.getExtensionByUrl(UNIT_VALUE_SET);
    if (!options.isEmpty() || unitValueSet == null) {
      return options;
    }
    return codings(valueSets.get(withoutVersion(unitValueSet.getValue().primitiveValue()))).stream()
        .map(DocumentationValue::valueCoding)
        .toList();
  }

  private static List<DocumentationEnableWhen> enableWhen(QuestionnaireItemComponent question) {
    return question.getEnableWhen().stream()
        .map(
            condition ->
                new DocumentationEnableWhen(
                    condition.getQuestion(),
                    condition.hasOperator() ? condition.getOperator().toCode() : null,
                    toValue(condition.getAnswer())))
        .toList();
  }

  private static List<DocumentationOption> options(
      QuestionnaireItemComponent question, Map<String, ValueSet> valueSets, List<Type> candidates) {
    List<DocumentationOption> options = new ArrayList<>();
    for (Questionnaire.QuestionnaireItemAnswerOptionComponent option : question.getAnswerOption()) {
      Extension xhtml = option.getValue().getExtensionByUrl(RENDERING_XHTML);
      options.add(
          new DocumentationOption(
              toValue(option.getValue()),
              option.getExtensionByUrl(OPTION_EXCLUSIVE) != null
                  && option.getExtensionByUrl(OPTION_EXCLUSIVE).getValue() instanceof BooleanType b
                  && b.booleanValue(),
              xhtml == null ? null : xhtml.getValue().primitiveValue()));
    }
    if (!question.hasAnswerOption()) {
      optionValues(question, valueSets).stream()
          .map(value -> new DocumentationOption(value, false, null))
          .forEach(options::add);
    }
    new LinkedHashSet<>(candidates.stream().map(DocumentationMapper::toValue).toList())
        .stream()
            .filter(value -> options.stream().noneMatch(option -> option.value().equals(value)))
            .map(value -> new DocumentationOption(value, false, null))
            .forEach(options::add);
    return options;
  }

  /** Whether the option is exclusive: no other answer may be given with it. */
  public static boolean exclusive(QuestionnaireItemComponent question, Type answer) {
    return question.getAnswerOption().stream()
        .filter(
            option -> option.getValue().equalsDeep(answer) || sameCoding(option.getValue(), answer))
        .anyMatch(
            option ->
                option.getExtensionByUrl(OPTION_EXCLUSIVE) != null
                    && option.getExtensionByUrl(OPTION_EXCLUSIVE).getValue()
                        instanceof BooleanType b
                    && b.booleanValue());
  }

  private static boolean sameCoding(Type a, Type b) {
    return a instanceof Coding x
        && b instanceof Coding y
        && Objects.equals(x.getSystem(), y.getSystem())
        && Objects.equals(x.getCode(), y.getCode());
  }

  private static List<DocumentationValue> optionValues(
      QuestionnaireItemComponent question, Map<String, ValueSet> valueSets) {
    if (question.hasAnswerOption()) {
      return question.getAnswerOption().stream().map(option -> toValue(option.getValue())).toList();
    }
    if (!question.hasAnswerValueSet()) {
      return List.of();
    }
    return codings(valueSets.get(withoutVersion(question.getAnswerValueSet())));
  }

  private static List<DocumentationValue> codings(ValueSet valueSet) {
    if (valueSet == null) {
      return List.of();
    }
    if (valueSet.getExpansion().hasContains()) {
      return valueSet.getExpansion().getContains().stream()
          .map(c -> coding(c.getSystem(), c.getCode(), c.getDisplay()))
          .toList();
    }
    return valueSet.getCompose().getInclude().stream()
        .flatMap(
            include ->
                include.getConcept().stream()
                    .map(c -> coding(include.getSystem(), c.getCode(), c.getDisplay())))
        .toList();
  }

  private static Map<String, ValueSet> valueSets(DtrPackage questionnairePackage) {
    Map<String, ValueSet> byUrl = new HashMap<>();
    questionnairePackage.valueSets().forEach(valueSet -> byUrl.put(valueSet.getUrl(), valueSet));
    return byUrl;
  }

  public static String withoutVersion(String canonical) {
    int bar = canonical.indexOf('|');
    return bar < 0 ? canonical : canonical.substring(0, bar);
  }

  private static DocumentationValue coding(String system, String code, String display) {
    return new DocumentationValue(
        null, null, null, null, null, null, new DocumentationCoding(system, code, display));
  }

  static DocumentationValue toValue(Type value) {
    return switch (value) {
      case BooleanType b ->
          new DocumentationValue(null, null, null, b.getValue(), null, null, null);
      case IntegerType i ->
          new DocumentationValue(null, i.getValue(), null, null, null, null, null);
      case DecimalType d ->
          new DocumentationValue(null, null, d.getValue(), null, null, null, null);
      case DateType d ->
          new DocumentationValue(null, null, null, null, d.getValueAsString(), null, null);
      case DateTimeType d ->
          new DocumentationValue(null, null, null, null, null, d.getValueAsString(), null);
      case Coding c -> coding(c.getSystem(), c.getCode(), c.getDisplay());
      case StringType s -> new DocumentationValue(s.getValue(), null, null, null, null, null, null);
      case Quantity q ->
          DocumentationValue.of(
              new DocumentationQuantity(q.getValue(), q.getUnit(), q.getSystem(), q.getCode()));
      case Reference r ->
          DocumentationValue.of(new DocumentationReference(r.getReference(), r.getDisplay()));
      case Attachment a ->
          DocumentationValue.of(
              new DocumentationAttachment(
                  a.getContentType(),
                  a.hasData() ? Base64.getEncoder().encodeToString(a.getData()) : null,
                  a.getTitle(),
                  a.hasSize() ? a.getSize() : null));
      case null, default -> new DocumentationValue(null, null, null, null, null, null, null);
    };
  }
}
