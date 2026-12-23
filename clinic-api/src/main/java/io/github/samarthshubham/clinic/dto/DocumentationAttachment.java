package io.github.samarthshubham.clinic.dto;

/** A file answer; {@code data} is the base64-encoded content. */
public record DocumentationAttachment(
    String contentType, String data, String title, Integer size) {}
