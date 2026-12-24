package io.github.samarthshubham.clinic.dto;

import java.math.BigDecimal;

public record DocumentationValue(
    String valueString,
    Integer valueInteger,
    BigDecimal valueDecimal,
    Boolean valueBoolean,
    String valueDate,
    String valueDateTime,
    DocumentationCoding valueCoding,
    DocumentationQuantity valueQuantity,
    DocumentationReference valueReference,
    DocumentationAttachment valueAttachment) {

  public DocumentationValue(
      String valueString,
      Integer valueInteger,
      BigDecimal valueDecimal,
      Boolean valueBoolean,
      String valueDate,
      String valueDateTime,
      DocumentationCoding valueCoding) {
    this(
        valueString,
        valueInteger,
        valueDecimal,
        valueBoolean,
        valueDate,
        valueDateTime,
        valueCoding,
        null,
        null,
        null);
  }

  public static DocumentationValue of(DocumentationQuantity quantity) {
    return new DocumentationValue(null, null, null, null, null, null, null, quantity, null, null);
  }

  public static DocumentationValue of(DocumentationReference reference) {
    return new DocumentationValue(null, null, null, null, null, null, null, null, reference, null);
  }

  public static DocumentationValue of(DocumentationAttachment attachment) {
    return new DocumentationValue(null, null, null, null, null, null, null, null, null, attachment);
  }
}
