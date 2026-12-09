package io.github.samarthshubham.payer.service;

import java.util.Set;

/**
 * The patients a client may export right now under one authorization, such as a provider's
 * attribution list or a partner payer's consents. Members in {@code nonSensitiveOnly} consented to
 * non-sensitive data only.
 */
public record ExportCohort(
    String key, String interaction, Set<String> members, Set<String> nonSensitiveOnly) {

  public ExportCohort {
    members = Set.copyOf(members);
    nonSensitiveOnly = Set.copyOf(nonSensitiveOnly);
  }
}
