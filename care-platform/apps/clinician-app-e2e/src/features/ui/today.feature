@ui
Feature: Clinician Today page

  Scenario: A clinician sees today's visit and the next patient
    Given I open the clinician app without signing in
    And a test patient "today"
    And "clinician" creates "appointment" with POST "/api/appointments":
      """
      {"patientId":"{patient}","practitionerId":"user-clinician","start":"{localDay:0}T00:05:00","end":"{localDay:0}T00:20:00","description":"Today page check","status":"booked"}
      """
    And "clinician" creates "arrival" with POST "/api/appointments/{appointment}/status":
      """
      {"status":"arrived"}
      """
    And "clinician" creates "visit" with POST "/api/encounters":
      """
      {"patientId":"{patient}","visitDate":"{localDay:0}","reason":"Follow-up","status":"finished","note":"Breathing easier on the stairs since the last visit."}
      """
    When I sign in to the clinician app as "clinician"
    Then I am on the Today page
    And today's schedule lists the test patient as next
    And the next patient card shows the note "Breathing easier on the stairs since the last visit."
    When I open the full day from Today
    Then the schedule shows the test patient as "arrived"

  Scenario: The front desk sees only the schedule
    Given a test patient "today-desk"
    And "clinician" creates "appointment" with POST "/api/appointments":
      """
      {"patientId":"{patient}","start":"{localDay:0}T00:25:00","end":"{localDay:0}T00:40:00","description":"Front desk check","status":"booked"}
      """
    When I sign in to the clinician app as "frontdesk"
    Then today's schedule lists the test patient
    And Today shows the schedule card only
