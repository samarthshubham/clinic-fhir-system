Feature: Seed today's visits

  One visit today for each demo patient, at a fixed clinic time, with the signed-in
  demo clinician. A rerun replaces them, so the schedule never doubles up.
  Runs after the patient and payer features: patients are recreated there, and their
  coverage exists by the time the visit is booked.

  Scenario: Seed today's visits
    Given today's visits are booked:
      | patientId            | time  | minutes | status    | description              |
      | seed-gerald-horton   | 09:00 | 30      | fulfilled | Blood pressure follow-up |
      | seed-sandra-okafor   | 09:30 | 45      | fulfilled | Annual review            |
      | seed-priya-nair      | 10:30 | 30      | arrived   | Allergy follow-up        |
      | seed-marcus-webb     | 11:15 | 30      | booked    | Lab results              |
      | seed-robert-osei     | 12:00 | 30      | booked    | Inhaler technique review |
      | seed-ramon-castillo  | 14:00 | 30      | booked    | Hypertension review      |
      | seed-tony-stark      | 15:30 | 30      | booked    | Chest pain follow-up     |
      | seed-aisha-chen      | 16:15 | 30      | booked    | New patient check-in     |
