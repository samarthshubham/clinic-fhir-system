@api
Feature: Patient and care team messages

  Background:
    Given the e2e login patients exist
    And the clinic organization exists

  Scenario: A patient writes to the care team, a clinician reads, replies and resolves
    Given I am signed in to the API as "e2e-patient"
    When I send POST "/api/messages/threads" with body:
      """
      {"patientId":"{other}","topic":"  Home cuff reads higher in the mornings  ","text":"My home cuff reads about 150 over 95 most mornings since the dose change."}
      """
    Then the response status is 201
    And the response field "patientId" is "e2e-patient-1"
    And the response field "topic" is "Home cuff reads higher in the mornings"
    And the response field "status" is "open"
    And the response field "messages.0.senderType" is "patient"
    And the response field "messages.0.readAt" is null
    When I remember the response field "id" as "thread"
    And I am signed in to the API as "clinician"
    And I send GET "/api/messages/threads?patientId=e2e-patient-1"
    Then the response status is 200
    And some item in "items" has "id" equal to "{thread}"
    And every item in "items" has "patientId" equal to "e2e-patient-1"
    When I send GET "/api/messages/threads/{thread}"
    Then the response status is 200
    And the response field "messages.0.readAt" is not empty
    And the response field "unreadCount" is "0"
    When I send POST "/api/messages/threads/{thread}/replies" with body:
      """
      {"text":"Please log your readings twice a day for a week and bring the cuff to your visit."}
      """
    Then the response status is 201
    And the response field "senderType" is "practitioner"
    And the response field "senderName" is not empty
    When I send POST "/api/messages/threads/{thread}/resolve"
    Then the response status is 200
    And the response field "status" is "resolved"
    Given I am signed in to the API as "e2e-patient"
    When I send GET "/api/messages/unread-count"
    Then the response field "unreadCount" is "1"
    When I send GET "/api/messages/threads"
    Then the response has 1 items
    And the response field "items.0.lastSenderType" is "practitioner"
    And the response field "items.0.unreadCount" is "1"
    When I send POST "/api/messages/threads/{thread}/read"
    Then the response status is 200
    And the response field "messages.1.readAt" is not empty
    When I send GET "/api/messages/unread-count"
    Then the response field "unreadCount" is "0"
    When I send POST "/api/messages/threads/{thread}/replies" with body:
      """
      {"text":"Will do, thanks."}
      """
    Then the response status is 201
    When I send GET "/api/messages/threads/{thread}"
    Then the response field "status" is "open"
    And the response field "messages" has 3 items

  Scenario: A patient cannot reach another patient's conversation
    Given I am signed in to the API as "clinician"
    When I send POST "/api/messages/threads" with body:
      """
      {"patientId":"e2e-patient-1","topic":"Lab results","text":"Your potassium is back in range."}
      """
    Then the response status is 201
    When I remember the response field "id" as "thread"
    And I am signed in to the API as "e2e-patient-2"
    And I send GET "/api/messages/threads/{thread}"
    Then the response status is 404
    When I send POST "/api/messages/threads/{thread}/replies" with body:
      """
      {"text":"Is this mine?"}
      """
    Then the response status is 404
    When I send POST "/api/messages/threads/{thread}/read"
    Then the response status is 404
    When I send GET "/api/messages/threads?patientId=e2e-patient-1"
    Then the response status is 404
    When I send GET "/api/messages/threads"
    Then the response status is 200
    And no item in "items" has "id" equal to "{thread}"
    Given I am signed in to the API as "e2e-patient"
    When I send POST "/api/messages/threads/{thread}/resolve"
    Then the response status is 403
    When I send GET "/api/messages/threads/{thread}"
    Then the response status is 200

  Scenario: Front desk has no access to messages
    Given I am signed in to the API as "frontdesk"
    When I send GET "/api/messages/threads"
    Then the response status is 403
    When I send GET "/api/messages/unread-count"
    Then the response status is 403

  Scenario: Message text and topic are validated
    Given I am signed in to the API as "clinician"
    When I send POST "/api/messages/threads" with body:
      """
      {"patientId":"e2e-patient-1","topic":"Lab results","text":"   "}
      """
    Then the response status is 400
    When I send POST "/api/messages/threads" with body:
      """
      {"topic":"Lab results","text":"Who is this for?"}
      """
    Then the response status is 400
    And the error message contains "patientId is required"
    When I send POST "/api/messages/threads/does-not-exist-{runId}/replies" with body:
      """
      {"text":"Hello"}
      """
    Then the response status is 404
