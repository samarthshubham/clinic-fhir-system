package io.github.samarthshubham.clinic.service.dtr;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Type;

/**
 * What a form's expressions give for its current answers, by linkId: calculated answers, the result
 * of each enableWhenExpression, candidate answers from candidateExpression and lookupQuestionnaire,
 * and the contextExpression guidance shown next to an item.
 */
public record DtrFormState(
    Map<String, List<Type>> calculated,
    Map<String, Boolean> enabledByExpression,
    Map<String, List<Type>> candidates,
    Map<String, List<Context>> contexts) {

  public static final DtrFormState NONE = new DtrFormState(Map.of(), Map.of(), Map.of(), Map.of());

  public DtrFormState {
    calculated = Map.copyOf(calculated);
    enabledByExpression = Map.copyOf(enabledByExpression);
    candidates = Map.copyOf(candidates);
    contexts = Map.copyOf(contexts);
  }

  public record Context(String label, List<String> values) {
    public Context {
      values = List.copyOf(values);
    }
  }

  public DtrFormState withCandidates(Map<String, List<Type>> more) {
    if (more.isEmpty()) {
      return this;
    }
    Map<String, List<Type>> merged = new HashMap<>(candidates);
    more.forEach(
        (linkId, values) ->
            merged.merge(linkId, values, (a, b) -> Stream.concat(a.stream(), b.stream()).toList()));
    return new DtrFormState(calculated, enabledByExpression, merged, contexts);
  }
}
