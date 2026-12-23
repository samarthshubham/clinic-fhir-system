Feature: Seed payer — prior authorizations

  Scenario: Tony Stark's backdated cardiac stress test is pended
    Given the seed has a payer-api system token
    When the seed submits the PAS fixture "request-cardiac-stress-test.json" 8 days ago
    Then the authorization response has a pended review action

  Scenario: Ramon Castillo's glucose monitor is approved automatically
    Given the seed has a payer-api system token
    When the seed submits the PAS fixture "request-cgm.json" for an automatic approval
    Then the authorization response has an approved review action

  Scenario: Priya Nair's stress test is past its decision due time in the clinic
    Given the provider patient "seed-priya-nair"
    And a service request is placed with CPT code "93015" display "Cardiac Stress Test" category "procedure" priority "routine" by "user-clinician" authored 9 days ago
    When the clinic submits the patient's order with CPT code "93015" for prior authorization 8 days ago
