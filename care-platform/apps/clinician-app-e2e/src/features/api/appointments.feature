@api
Feature: Appointments

  Background:
    Given I am signed in to the API as "clinician"
    And a test patient "patient"

  Scenario: Schedule an appointment
    When I send POST "/api/appointments" with body:
      """
      {"patientId":"{patient}","start":"{daysAhead:3}T09:00:00","end":"{daysAhead:3}T09:30:00","description":"Follow-up visit","status":"booked"}
      """
    Then the response status is 201
    And the response field "description" is "Follow-up visit"
    And the response field "status" is "booked"

  Scenario: Schedule an appointment with a practitioner
    Given "admin" creates "practitioner" with POST "/api/practitioners":
      """
      {"firstName":"Dana","lastName":"E2E-{runId}","specialty":"Cardiology"}
      """
    When I send POST "/api/appointments" with body:
      """
      {"patientId":"{patient}","practitionerId":"{practitioner}","start":"{daysAhead:4}T10:00:00","end":"{daysAhead:4}T10:30:00","status":"booked"}
      """
    Then the response status is 201
    And the response field "practitionerId" is "{practitioner}"

  Scenario: List appointments by patient
    Given "clinician" creates "appointment" with POST "/api/appointments":
      """
      {"patientId":"{patient}","start":"{daysAhead:2}T09:00:00","end":"{daysAhead:2}T09:30:00","description":"Check-in","status":"booked"}
      """
    When I send GET "/api/appointments?patientId={patient}"
    Then the response status is 200
    And the response has 1 items

  Scenario: Appointment without a start time is rejected
    When I send POST "/api/appointments" with body:
      """
      {"patientId":"{patient}","end":"{daysAhead:2}T09:30:00","status":"booked"}
      """
    Then the response status is 400

  Scenario: The schedule lists a day's appointments with patient details
    Given "clinician" creates "appointment" with POST "/api/appointments":
      """
      {"patientId":"{patient}","start":"{localDay:40}T00:15:00","end":"{localDay:40}T00:45:00","description":"Early visit","status":"booked"}
      """
    When I send GET "/api/appointments?from={localDay:40}&to={localDay:40}"
    Then the response status is 200
    And some item in "items" has "patientId" equal to "{patient}"
    And the response field "items.0.patientName" is not empty

  Scenario: An appointment moves from booked to arrived to fulfilled
    Given "clinician" creates "appointment" with POST "/api/appointments":
      """
      {"patientId":"{patient}","start":"{localDay:2}T09:00:00","end":"{localDay:2}T09:30:00","status":"booked"}
      """
    When I send POST "/api/appointments/{appointment}/status" with body:
      """
      {"status":"arrived"}
      """
    Then the response status is 200
    And the response field "status" is "arrived"
    When I send POST "/api/appointments/{appointment}/status" with body:
      """
      {"status":"fulfilled"}
      """
    Then the response status is 200
    And the response field "status" is "fulfilled"
    When I send POST "/api/appointments/{appointment}/status" with body:
      """
      {"status":"cancelled"}
      """
    Then the response status is 422

  Scenario: A booked appointment cannot be fulfilled without arriving
    Given "clinician" creates "appointment" with POST "/api/appointments":
      """
      {"patientId":"{patient}","start":"{localDay:2}T10:00:00","end":"{localDay:2}T10:30:00","status":"booked"}
      """
    When I send POST "/api/appointments/{appointment}/status" with body:
      """
      {"status":"fulfilled"}
      """
    Then the response status is 422
    When I send POST "/api/appointments/{appointment}/status" with body:
      """
      {"status":"noshow"}
      """
    Then the response status is 200
