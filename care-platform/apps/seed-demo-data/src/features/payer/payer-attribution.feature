Feature: Seed payer — member attribution and provider sharing opt-outs

  Publish the Praxis Clinic attribution list and keep opted-out members
  separately in the payer HAPI.

  Scenario: Attribute active members to Praxis Clinic
    Given the payer HAPI has the Praxis Clinic attribution group for these members:
      | memberId  | optedOut |
      | PHP-10001 | false    |
      | PHP-10002 | false    |
      | PHP-10003 | false    |
      | PHP-10004 | false    |
      | PHP-10005 | false    |
      | PHP-10006 | false    |
      | PHP-10007 | true     |
