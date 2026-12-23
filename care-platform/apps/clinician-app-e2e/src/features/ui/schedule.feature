@ui
Feature: Clinician schedule

  Scenario: A clinician checks a patient in and starts the visit
    Given a test patient "schedule"
    And "clinician" creates "appointment" with POST "/api/appointments":
      """
      {"patientId":"{patient}","practitionerId":"user-clinician","start":"{localDay:0}T07:00:00","end":"{localDay:0}T07:30:00","description":"Schedule check","status":"booked"}
      """
    And I sign in to the clinician app as "clinician"
    When I open the schedule
    Then the schedule shows the test patient as "booked"
    When I check the test patient in
    Then the schedule shows the test patient as "arrived"
    When I start the test patient's visit
    Then the chart header shows the test patient

  Scenario: The front desk books a visit and checks the patient in without chart access
    Given a test patient "desk"
    And I sign in to the clinician app as "frontdesk"
    When I open the schedule
    And I book a visit today at "07:45" for the test patient
    Then the schedule shows the test patient as "booked"
    And the schedule offers no chart for the test patient
    When I check the test patient in
    Then the schedule shows the test patient as "arrived"
