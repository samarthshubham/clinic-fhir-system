@journey @payer
Feature: Prior authorization for an MRI

  Scenario: The clinician, reviewer and patient see the same approved MRI authorization
    Given the payer can validate a PAS submission
    And the payer offers the MRI documentation questionnaire
    And the e2e patient account has a chart
    And a Praxis Gold PPO member "mri-journey-member" born on "1985-03-14"
    And the test patient has Praxis Gold PPO coverage as member "mri-journey-member"
    And the test patient has a chart diagnosis of low back pain
    And "clinician" creates "visit" with POST "/api/encounters":
      """
      {"patientId":"{patient}","visitDate":"{daysAgo:0}","reason":"Conservative therapy follow-up","status":"finished","note":"Reviewed progress after seven weeks of supervised mobility exercises."}
      """
    And I sign in to the clinician app as "clinician"
    When I open the test patient's chart
    And I place the order "MRI lumbar spine without contrast" with CPT code "72148" in category "Imaging"
    Then the order dialog shows the coverage badge "PA needed"
    And the order dialog shows the card "Prior authorization needed: MRI lumbar spine without contrast"
    When I open documentation from the order dialog
    Then the MRI form shows the diagnosis prefilled from the chart
    When I enter 7 weeks of conservative therapy with no deficit or prior imaging and complete the MRI documentation
    Then the clinician app logged no errors during documentation
    When I close documentation
    And I close the order dialog
    And I submit prior authorization for "MRI lumbar spine without contrast" in place of service "11"
    Then the order "MRI lumbar spine without contrast" shows prior authorization "Pended"
    When the reviewer opens the queued order "MRI lumbar spine without contrast" for "mri-journey-member" and requests documents
    Then the order "MRI lumbar spine without contrast" shows prior authorization "Documents requested"
    When I open the clinician inbox
    Then the test patient's Inbox entry says "Prior authorization documents requested"
    And the pending review is waiting on documents
    When I attach the visit note from the request
    And the reviewer approves the queued order "MRI lumbar spine without contrast" for "mri-journey-member" with the visit note
    Then payer Provenance records the reviewer's approval
    And the clinician Inbox shows the approved authorization number for the test patient
    When the patient signs in to the patient app as "e2e-patient"
    Then the patient opens My insurance and sees the approved authorization for the order
