@ui
Feature: Messages with the care team

  Background:
    Given the e2e login patients exist
    And the clinic organization exists
    And "clinician" creates "refill-thread" with POST "/api/messages/threads":
      """
      {"patientId":"{patient}","topic":"Tablet check-in after week two","text":"How are you getting on with the new tablets?"}
      """
    And the patient signs in to the patient app as "e2e-patient"

  Scenario: A patient reads a message from the care team and replies
    When the patient opens Messages
    Then the patient sees the unread conversation "Tablet check-in after week two" and a dot on the Messages tab
    When the patient opens the conversation "Tablet check-in after week two"
    Then the conversation shows "How are you getting on with the new tablets?" from the care team
    And the Messages tab has no dot after going back to the list
    When the patient opens the conversation "Tablet check-in after week two"
    And the patient replies "Taking them with breakfast, no trouble so far."
    Then the conversation shows "Taking them with breakfast, no trouble so far." from the patient

  Scenario: A patient starts a new conversation
    When the patient opens Messages
    And the patient sends a new message without a topic or text
    Then the patient is asked for the topic and the message
    When the patient sends a new message "Sick note" saying "Could you send me a sick note for Friday?"
    Then the conversation shows "Could you send me a sick note for Friday?" from the patient
