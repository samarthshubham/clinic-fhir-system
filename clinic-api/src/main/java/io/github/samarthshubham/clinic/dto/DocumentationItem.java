package io.github.samarthshubham.clinic.dto;

import java.util.List;

/**
 * A form item. {@code enabledByExpression} is the result of its enableWhenExpression, or null when
 * it has none; {@code calculated} items take their answers from a calculatedExpression.
 */
public record DocumentationItem(
    String linkId,
    String prefix,
    String text,
    String textXhtml,
    String type,
    boolean required,
    boolean repeats,
    boolean readOnly,
    boolean hidden,
    boolean calculated,
    List<DocumentationOption> options,
    List<DocumentationEnableWhen> enableWhen,
    String enableBehavior,
    Boolean enabledByExpression,
    List<String> mimeTypes,
    List<DocumentationCoding> unitOptions,
    List<String> referenceResources,
    String lookupQuestionnaire,
    List<DocumentationContext> context,
    List<DocumentationAnswer> answers,
    List<DocumentationItem> items) {}
