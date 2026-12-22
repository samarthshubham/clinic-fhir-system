package io.github.samarthshubham.clinic.mapper;

import static io.github.samarthshubham.clinic.support.FhirDates.localDate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.samarthshubham.clinic.dto.GoalRequest;
import io.github.samarthshubham.clinic.dto.GoalResponse;
import java.time.LocalDate;
import org.hl7.fhir.exceptions.FHIRException;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Goal;
import org.hl7.fhir.r4.model.Quantity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GoalMapperTest {

  private static final LocalDate DUE = LocalDate.of(2026, 9, 30);

  private final GoalMapper mapper = new GoalMapper();

  @Test
  void mapsGoalWithMeasurableTarget() {
    Goal goal =
        mapper.toFhir(
            new GoalRequest(
                "p1",
                "Lower systolic BP",
                "active",
                "8480-6",
                "Systolic blood pressure",
                130.0,
                "mm[Hg]",
                DUE,
                null));

    assertThat(goal.getSubject().getReference()).isEqualTo("Patient/p1");
    assertThat(goal.getLifecycleStatus()).isEqualTo(Goal.GoalLifecycleStatus.ACTIVE);
    assertThat(goal.getDescription().getText()).isEqualTo("Lower systolic BP");
    Goal.GoalTargetComponent target = goal.getTargetFirstRep();
    Coding measure = target.getMeasure().getCodingFirstRep();
    assertThat(measure.getSystem()).isEqualTo("http://loinc.org");
    assertThat(measure.getCode()).isEqualTo("8480-6");
    assertThat(measure.getDisplay()).isEqualTo("Systolic blood pressure");
    Quantity detail = target.getDetailQuantity();
    assertThat(detail.getValue().doubleValue()).isEqualTo(130.0);
    assertThat(detail.getUnit()).isEqualTo("mm[Hg]");
    assertThat(detail.getSystem()).isEqualTo("http://unitsofmeasure.org");
    assertThat(detail.getCode()).isEqualTo("mm[Hg]");
    assertThat(localDate(target.getDueDateType().getValue())).isEqualTo(DUE);
  }

  @ParameterizedTest
  @ValueSource(strings = {"<", "<=", ">=", ">"})
  void targetComparatorIsStoredOnTheTargetQuantityAndReadBack(String comparator) {
    Goal goal =
        mapper.toFhir(
            new GoalRequest(
                "p1", "SpO2", "active", "59408-5", "SpO2", 95.0, "%", null, comparator));
    goal.setId("g1");

    assertThat(goal.getTargetFirstRep().getDetailQuantity().getComparator().toCode())
        .isEqualTo(comparator);
    assertThat(mapper.toResponse(goal).targetComparator()).isEqualTo(comparator);
  }

  @Test
  void targetWithoutAComparatorStoresNone() {
    Goal goal =
        mapper.toFhir(
            new GoalRequest("p1", "SpO2", "active", "59408-5", "SpO2", 95.0, "%", null, null));

    assertThat(goal.getTargetFirstRep().getDetailQuantity().hasComparator()).isFalse();
    assertThat(mapper.toResponse(goal).targetComparator()).isNull();
  }

  @Test
  void targetWithoutDueDateHasNoDue() {
    Goal goal =
        mapper.toFhir(
            new GoalRequest(
                "p1", "Reach 75 kg", "active", "29463-7", "Weight", 75.0, "kg", null, null));

    assertThat(goal.getTargetFirstRep().hasDue()).isFalse();
  }

  @Test
  void targetKeepsNullDisplayAndUnit() {
    Goal goal =
        mapper.toFhir(
            new GoalRequest("p1", "Steps", "active", "41950-7", null, 8000.0, null, null, null));

    Goal.GoalTargetComponent target = goal.getTargetFirstRep();
    assertThat(target.getMeasure().getCodingFirstRep().hasDisplay()).isFalse();
    assertThat(target.getDetailQuantity().hasUnit()).isFalse();
    assertThat(target.getDetailQuantity().getValue().doubleValue()).isEqualTo(8000.0);
  }

  @Test
  void unknownStatusIsRejected() {
    GoalRequest request =
        new GoalRequest("p1", "Steps", "ongoing", null, null, null, null, null, null);

    assertThatThrownBy(() -> mapper.toFhir(request)).isInstanceOf(FHIRException.class);
  }

  @Test
  void noTargetWithoutMeasureCodeOrValue() {
    Goal withoutValue =
        mapper.toFhir(
            new GoalRequest(
                "p1", "Walk daily", "proposed", "29463-7", null, null, null, DUE, null));
    Goal withoutCode =
        mapper.toFhir(
            new GoalRequest("p1", "Walk daily", "proposed", null, null, 5.0, "km", DUE, null));

    assertThat(withoutValue.getTarget()).isEmpty();
    assertThat(withoutCode.getTarget()).isEmpty();
  }

  @Test
  void toResponseIsTheReverseOfToFhir() {
    Goal goal =
        mapper.toFhir(
            new GoalRequest(
                "p1", "Lower BP", "active", "8480-6", "Systolic BP", 130.0, "mm[Hg]", DUE, null));
    goal.setId("g1");

    assertThat(mapper.toResponse(goal))
        .isEqualTo(
            new GoalResponse(
                "g1",
                "p1",
                "Lower BP",
                "active",
                "8480-6",
                "Systolic BP",
                130.0,
                "mm[Hg]",
                DUE,
                null));
  }

  @Test
  void toResponseWithoutTargetLeavesTargetFieldsNull() {
    Goal goal =
        mapper.toFhir(
            new GoalRequest("p1", "Walk daily", "active", null, null, null, null, DUE, null));
    goal.setId("g1");

    assertThat(mapper.toResponse(goal))
        .isEqualTo(
            new GoalResponse(
                "g1", "p1", "Walk daily", "active", null, null, null, null, null, null));
  }

  @Test
  void toResponseToleratesTargetWithoutMeasureOrDetail() {
    Goal goal = new Goal();
    goal.addTarget();
    goal.setId("g1");

    assertThat(mapper.toResponse(goal))
        .isEqualTo(new GoalResponse("g1", null, null, null, null, null, null, null, null, null));
  }

  @Test
  void toResponseKeepsTheStoredTargetDate() {
    Goal goal = new Goal();
    goal.addTarget().setDue(new DateType("2026-09-30"));
    goal.setId("g1");

    assertThat(mapper.toResponse(goal).targetDate()).isEqualTo(DUE);
  }
}
