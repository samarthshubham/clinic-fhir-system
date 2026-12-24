@ui
Feature: Recording vitals

  Background:
    Given the e2e login patients exist
    And the patient signs in to the patient app as "e2e-patient"

  Scenario: A patient records blood pressure and sees it in their history
    When the patient records blood pressure 128 over 82 in the patient app
    Then the patient sees the blood pressure "128/82" on the vitals page

  Scenario: The recorded reading is stored on the patient's own chart
    When the patient records blood pressure 133 over 85 in the patient app
    And I am signed in to the API as "e2e-patient"
    And I send GET "/api/vitals?patientId={patient}&type=systolic"
    Then the response has 1 items
    And the response field "items.0.value" is "133"

  Scenario: The review step shows the reading before it is saved
    When the patient enters blood pressure 165 over 100 without saving
    Then the review step shows blood pressure "165/100"

  Scenario: Oxygen under the minimum is warned about and flagged
    When the patient records an oxygen reading of 94 percent in the patient app
    Then the patient sees oxygen flagged below 95 percent on the vitals and home pages

  Scenario Outline: Chart date labels stay inside each vitals chart
    Given "clinician" creates "earlier-reading" with POST "/api/vitals":
      """
      {"patientId":"{patient}","effectiveDate":"{daysAgo:10}","systolicBp":124,"diastolicBp":81,"spo2Percent":97,"heartRateBpm":72,"weightKg":68}
      """
    And "clinician" creates "latest-reading" with POST "/api/vitals":
      """
      {"patientId":"{patient}","effectiveDate":"{daysAgo:0}","systolicBp":127,"diastolicBp":83,"spo2Percent":98,"heartRateBpm":75,"weightKg":69}
      """
    When the patient opens the vitals page on a screen <width> pixels wide
    Then every vitals chart shows its last date label inside the chart

    Examples:
      | width |
      | 390   |
      | 1280  |
