@ui
Feature: Clinician skip link

  Scenario: A keyboard user skips to the content of a patient chart
    Given a test patient "skip-link"
    And I sign in to the clinician app as "clinician"
    When I open the test patient's chart
    Then the chart header shows the test patient
    When I activate the skip link with the keyboard
    Then focus is on the main content
    And I am still on the test patient's chart
