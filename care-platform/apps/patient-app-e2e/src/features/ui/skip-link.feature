@ui
Feature: Patient skip link

  Scenario: A keyboard user skips to the content of the vitals page
    Given the e2e login patients exist
    And the patient signs in to the patient app as "e2e-patient"
    When the patient opens the vitals page
    And I activate the skip link with the keyboard
    Then focus is on the main content
    And the patient is still on the vitals page
