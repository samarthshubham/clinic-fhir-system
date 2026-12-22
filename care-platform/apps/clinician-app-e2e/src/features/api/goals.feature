@api
Feature: Goals

  Background:
    Given I am signed in to the API as "clinician"
    And a test patient "patient"

  Scenario: Create a goal
    When I send POST "/api/goals" with body:
      """
      {"patientId":"{patient}","description":"Bring systolic BP under 130","status":"active","targetMeasureCode":"8480-6","targetMeasureDisplay":"Systolic BP","targetValue":130,"targetUnit":"mm[Hg]","targetDate":"{daysAhead:90}"}
      """
    Then the response status is 201
    And the response field "description" is "Bring systolic BP under 130"
    And the response field "targetMeasureCode" is "8480-6"

  Scenario: A minimum target is on track when the reading is above it
    Given the test patient has these vitals:
      | daysAgo | spo2 |
      | 1       | 97   |
    And "clinician" creates "goal" with POST "/api/goals":
      """
      {"patientId":"{patient}","description":"Hold resting oxygen saturation at 95 or more","status":"active","targetMeasureCode":"59408-5","targetValue":95,"targetUnit":"%","targetDate":"{daysAhead:60}","targetComparator":">="}
      """
    And "clinician" creates "plan" with POST "/api/care-plans":
      """
      {"patientId":"{patient}","title":"Home oxygen titration review","status":"active","periodStart":"{daysAgo:1}","goalIds":["{goal}"]}
      """
    When I send GET "/api/dashboard/{patient}"
    Then the response status is 200
    And the response field "activeCarePlan.goals.0.targetComparator" is ">="
    And the response field "activeCarePlan.goals.0.progress.onTrack" is "true"
    And the response field "activeCarePlan.goals.0.progress.percentToGoal" is "100"

  Scenario: List goals by patient
    Given "clinician" creates "goal" with POST "/api/goals":
      """
      {"patientId":"{patient}","description":"Lose 5 kg","status":"active","targetMeasureCode":"29463-7","targetValue":65,"targetUnit":"kg","targetDate":"{daysAhead:60}"}
      """
    When I send GET "/api/goals?patientId={patient}"
    Then the response status is 200
    And the response has 1 items

  Scenario: Goal without a description is rejected
    When I send POST "/api/goals" with body:
      """
      {"patientId":"{patient}","status":"active"}
      """
    Then the response status is 400
