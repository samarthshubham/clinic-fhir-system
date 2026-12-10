@ui
Feature: Clinician prior authorization

  Scenario: Submit a stress test and receive the payer's approval
    Given the payer can validate a PAS submission
    And a Praxis Gold PPO member "pas-member"
    And a test patient "pas"
    And the test patient has Praxis Gold PPO coverage as member "pas-member"
    And I sign in to the clinician app as "clinician"
    When I open the test patient's chart
    And I place the order "Cardiac stress test" with CPT code "93015" in category "Procedure"
    And I close the order dialog
    And I submit prior authorization for "Cardiac stress test" in place of service "11"
    Then the order "Cardiac stress test" shows prior authorization "Pended"
    When the payer approves the test patient's cardiac stress test
    Then the order "Cardiac stress test" shows prior authorization "Approved" and its authorization number
    When I open the clinician Inbox for the prior authorization decision
    Then the test patient's Inbox entry says "Prior authorization approved"
    And the clinician app logged no errors during prior authorization

  Scenario: The clinician sends requested documents and the payer can resume review
    Given the payer can validate a PAS submission
    And a Praxis Gold PPO member "cdex-member"
    And a test patient "pas"
    And the test patient has Praxis Gold PPO coverage as member "cdex-member"
    And "clinician" creates "report" with POST "/api/diagnostic-reports":
      """
      {"patientId":"{patient}","title":"Follow-up exercise report","status":"final","issued":"{daysAgo:0}","conclusion":"Exercise stopped for fatigue. Sinus rhythm recovered promptly."}
      """
    And "clinician" creates "visit" with POST "/api/encounters":
      """
      {"patientId":"{patient}","visitDate":"{daysAgo:0}","reason":"Follow-up","status":"finished","note":"Reviewed the exercise report with the patient."}
      """
    And I sign in to the clinician app as "clinician"
    When I open the test patient's chart
    And I place the order "Cardiac stress test" with CPT code "93015" in category "Procedure"
    And I close the order dialog
    And I submit prior authorization for "Cardiac stress test" in place of service "11"
    Then the order "Cardiac stress test" shows prior authorization "Pended"
    When the reviewer requests documents through the payer app
    Then the order "Cardiac stress test" shows prior authorization "Documents requested"
    When I open the clinician Inbox for the prior authorization decision
    Then the test patient's Inbox entry says "Prior authorization documents requested"
    And the pending review is waiting on documents
    When I send the diagnostic report and visit note from the request
    Then the payer review is queued with both documents
    And the clinician app logged no errors during prior authorization

  Scenario: Supporting documents reach the review screen with the initial request
    Given the payer can validate a PAS submission
    And a Praxis Gold PPO member "pas-documents-member"
    And a test patient "pas"
    And the test patient has Praxis Gold PPO coverage as member "pas-documents-member"
    And "clinician" creates "visit" with POST "/api/encounters":
      """
      {"patientId":"{patient}","visitDate":"{daysAgo:0}","reason":"Follow-up","status":"finished","note":"Discussed pacing exercise while awaiting the stress test."}
      """
    And I sign in to the clinician app as "clinician"
    When I open the test patient's chart
    And I place the order "Cardiac stress test" with CPT code "93015" in category "Procedure"
    And I close the order dialog
    And I submit prior authorization for "Cardiac stress test" in place of service "11" with document "Visit note"
    Then the order "Cardiac stress test" shows prior authorization "Pended"
    And the clinician app logged no errors during prior authorization
    And the payer review screen shows the submitted document "Visit note"

  Scenario: A pended request past its decision due time is marked overdue
    Given the payer can validate a PAS submission
    And a Praxis Gold PPO member "pas-overdue-member"
    And a test patient "pas"
    And the test patient has Praxis Gold PPO coverage as member "pas-overdue-member"
    And I sign in to the clinician app as "clinician"
    When I open the test patient's chart
    And I place the order "Cardiac stress test" with CPT code "93015" in category "Procedure"
    And I close the order dialog
    And I submit prior authorization for "Cardiac stress test" in place of service "11"
    Then the order "Cardiac stress test" shows prior authorization "Pended"
    When the clinic recorded the submission 8 days ago
    Then the order "Cardiac stress test" shows its decision overdue
    When I open the clinician Inbox for the prior authorization decision
    Then the test patient's Inbox shows "Prior authorization decision overdue" after the next decision refresh
    And the clinician app logged no errors during prior authorization
