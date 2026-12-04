package io.github.samarthshubham.payer.service;

import static io.github.samarthshubham.payer.service.ClaimSubmitService.DECISION_DEADLINE;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.hl7.fhir.r4.model.Claim;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Extension;
import org.springframework.stereotype.Component;

@Component
public class SlaClock {

  static final Duration EXPEDITED = Duration.ofHours(72);
  static final Duration STANDARD = Duration.ofDays(7);

  private final Clock clock;

  public SlaClock(Clock clock) {
    this.clock = clock;
  }

  public Instant now() {
    return clock.instant();
  }

  /** The submission time the clock runs from: the claim's created time, never in the future. */
  public Instant received(Instant created) {
    return received(created, now());
  }

  Instant received(Instant created, Instant now) {
    return created == null || created.isAfter(now) ? now : created;
  }

  Duration remaining(Instant deadline, Instant now) {
    return Duration.between(now, deadline);
  }

  Instant deadlineFor(Claim claim, boolean expedited, Instant now) {
    Extension stored = claim.getExtensionByUrl(DECISION_DEADLINE);
    return stored != null && stored.getValue() instanceof DateTimeType time && time.hasValue()
        ? time.getValue().toInstant()
        : decisionDeadline(
            received(claim.hasCreated() ? claim.getCreated().toInstant() : null, now), expedited);
  }

  public Instant decisionDeadline(Instant received, boolean expedited) {
    return received.plus(expedited ? EXPEDITED : STANDARD);
  }
}
