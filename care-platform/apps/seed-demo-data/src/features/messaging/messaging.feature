Feature: Seed patient and care team conversations

  Three conversations for the clinician Inbox and the patient app: one answered,
  one waiting with an unread patient message, and one resolved. Each message has a
  fixed identifier and is written with a conditional update.

  Background: Infrastructure provisioned
    Given organization "seed-default-org" is provisioned

  Scenario: Priya Nair asks about a medication and is answered
    Given patient "seed-priya-nair" has an open conversation about "Cetirizine with my new medication":
      | ref      | from      | daysAgo | sent  | read  | text                                                                                                                          |
      | PXM-4071 | patient   | 2       | 09:14 | 10:02 | I have been given a new medicine for a sinus infection. Can I keep taking my cetirizine with it?                               |
      | PXM-4072 | clinician | 2       | 11:30 |       | Yes, you can keep taking cetirizine once a day. If it makes you unusually sleepy, stop it for now and send us the medicine name. |

  Scenario: Gerald Horton sends home blood pressure readings
    Given patient "seed-gerald-horton" has an open conversation about "Home BP readings":
      | ref      | from    | daysAgo | sent  | read | text                                                                                                                  |
      | PXM-4085 | patient | 1       | 08:20 |      | My home readings this week were between 138/88 and 146/92. Should I change anything before my next visit? |

  Scenario: Tony Stark arranges a stress test
    Given patient "seed-tony-stark" has a resolved conversation about "Stress test scheduling":
      | ref      | from      | daysAgo | sent  | read  | text                                                                                                  |
      | PXM-4093 | patient   | 6       | 14:05 | 15:10 | When can I come in for the stress test? Mornings work best for me.                                    |
      | PXM-4094 | clinician | 6       | 15:40 | 17:25 | We can book you on a weekday morning. The front desk will call you to confirm the date and the time. |
