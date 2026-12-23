Feature: Seed payer — open orders for the orders worklist

  Placed once the members have coverage, so each order gets a coverage check. Together with
  the overdue and completed orders of the other features, every worklist view has rows.

  Scenario: Marcus Webb has a covered lab order and a stress test to submit
    Given the provider patient "seed-marcus-webb"
    And a service request is placed with LOINC code "58410-2" display "CBC panel" category "laboratory" priority "routine" by "user-clinician" authored 3 days ago
    And a service request is placed with CPT code "93015" display "Exercise stress test" category "procedure" priority "routine" by "user-clinician" authored 2 days ago

  Scenario: Ramon Castillo's glucose monitor has documentation in progress
    Given the provider patient "seed-ramon-castillo"
    And a service request is placed with HCPCS code "E2103" display "Glucose monitor and reader" category "equipment" priority "routine" by "user-clinician" authored 2 days ago
    And the documentation of the last service request is saved with yes to:
      | diabetes-diagnosis |

  Scenario: Robert Osei's stress test is with the payer
    Given the provider patient "seed-robert-osei"
    And a service request is placed with CPT code "93015" display "Cardiac stress test" category "procedure" priority "routine" by "user-clinician" authored 1 days ago
    When the clinic submits the patient's order with CPT code "93015" for prior authorization 1 days ago
