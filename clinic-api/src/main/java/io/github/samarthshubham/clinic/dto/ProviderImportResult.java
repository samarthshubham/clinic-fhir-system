package io.github.samarthshubham.clinic.dto;

public record ProviderImportResult(
    Integer retryAfterSeconds, int imported, int unchanged, int unmatched) {}
