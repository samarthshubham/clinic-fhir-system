@journey @ui
Feature: A patient and the care team message each other

  Background:
    Given the e2e login patients exist
    And the clinic organization exists

  Scenario: The patient sends a message, the clinician replies and the patient sees the reply
    When the patient signs in to the patient app as "e2e-patient"
    And the patient opens Messages
    And the patient starts a new message
    And the patient sends a new message "Dizzy after the new tablets" saying "I felt dizzy this morning after the second tablet."
    And I sign in to the clinician app as "clinician"
    Then Today lists an unread message about "Dizzy after the new tablets"
    When I open the unread message "Dizzy after the new tablets" from Today
    Then the inbox conversation shows "I felt dizzy this morning after the second tablet."
    When I reply "Take it with food tomorrow and tell us if it happens again." in the inbox conversation
    Then the inbox conversation shows "Take it with food tomorrow and tell us if it happens again."
    When I mark the inbox conversation resolved
    Then the clinician app logged no errors in the inbox
    When the patient returns to Messages
    And the patient opens the conversation "Dizzy after the new tablets"
    Then the conversation shows "Take it with food tomorrow and tell us if it happens again." from the care team
