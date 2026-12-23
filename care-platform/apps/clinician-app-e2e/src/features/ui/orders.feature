@ui
Feature: Clinician orders worklist

  Scenario: A clinician submits prior authorization from the orders that need action
    Given the payer can validate a PAS submission
    And a Praxis Gold PPO member "worklist-member"
    And a test patient "worklist"
    And the test patient has Praxis Gold PPO coverage as member "worklist-member"
    And "clinician" creates "order" with POST "/api/service-requests":
      """
      {"patientId":"{patient}","practitionerId":"user-clinician","display":"Cardiac stress test","codeSystem":"http://www.ama-assn.org/go/cpt","code":"93015","category":"Procedure","status":"active","priority":"routine","authoredOn":"{daysAgo:0}"}
      """
    And I sign in to the clinician app as "clinician"
    When I open the orders worklist
    Then the worklist row for the test patient shows "PA needed"
    When I submit prior authorization from the worklist in place of service "11"
    Then the worklist no longer lists the test patient
    When I show the "Awaiting payer" orders
    Then the worklist row for the test patient shows "PA pended"
    When I view the test patient's order
    Then the chart header shows the test patient
