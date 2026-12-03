@ui
Feature: My insurance

  Scenario: A patient can view their payer coverage, authorization decision, and claim
    Given the e2e login patients exist
    And the patient's chart is linked to an insured payer member with a claim and an approved authorization
    When the patient signs in to the patient app as "e2e-patient"
    And the patient opens My insurance
    Then the patient sees the linked coverage, the approved authorization, and the processed claim
