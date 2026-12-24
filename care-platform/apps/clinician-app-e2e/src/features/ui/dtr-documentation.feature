@ui
Feature: DTR documentation with the payer's form elements

  Scenario: Complete echocardiogram documentation
    Given a Praxis Gold PPO member "echo-dtr-member"
    And a test patient "echo-dtr"
    And the test patient has Praxis Gold PPO coverage as member "echo-dtr-member"
    And the payer offers the echocardiogram documentation questionnaire
    And the test patient has a chart diagnosis of heart failure
    And I sign in to the clinician app as "clinician"
    When I open the test patient's chart
    And I place the order "Transthoracic echocardiogram" with CPT code "93306" in category "Imaging"
    And I open documentation from the order dialog
    Then the echocardiogram form shows the chart indication and the reviewing network
    When I pick the chart diagnosis, attach the prior report and enter an ejection fraction of 35
    Then the echocardiogram form asks for the treatment changes
    When I describe the treatment changes and try to complete the echocardiogram documentation
    Then the echocardiogram form needs my signature
    When I sign and complete the echocardiogram documentation
    Then the echocardiogram documentation is signed and complete
    And the clinician app logged no errors during documentation
