Feature: Seed payer — Plan-Net directory

  Publish the clinic's demo clinicians with their public practice location,
  specialty, service and network. Keep the payer and plan ids used by members.

  Scenario: Publish the Praxis provider directory
    Given payer organization "PHP01" named "Praxis Health Plan" is in the payer HAPI
    And the payer HAPI has these Plan-Net fixtures:
      | file                                       |
      | search-parameter-organization-address.json |
      | organization-group.json                    |
      | organization-payer.json                    |
      | organization-clinic.json                   |
      | location-illinois.json                     |
      | location-campus.json                       |
      | organization-network.json                  |
      | endpoint.json                              |
      | location-clinic.json                       |
      | healthcare-service.json                    |
      | practitioner.json                          |
      | practitioner-clinician.json                |
      | practitioner-role-aisha.json               |
      | practitioner-role-anika.json               |
      | organization-affiliation.json              |
      | insurance-plan.json                        |
      | insurance-plan-silver.json                 |
      | organization-licensing-board.json          |
      | organization-specialty-board.json          |
    Then the public directory has these search matches:
      | type                    | query                                      | id                            |
      | Practitioner            | given=Aisha&family=Patel                   | aisha-patel                   |
      | Practitioner            | given=Anika&family=Patel                   | anika-patel                   |
      | PractitionerRole        | specialty=207R00000X&location.address-city=Springfield&network=Organization/praxis-standard-network | praxis-aisha-internal-medicine |
      | Location                | address-city=Springfield                   | praxis-clinic-location        |
      | HealthcareService       | coverage-area=Location/state-of-illinois  | praxis-primary-care           |
      | Organization            | coverage-area=Location/state-of-illinois  | praxis-standard-network       |
      | OrganizationAffiliation | participating-organization=Organization/praxis-clinic | praxis-clinic-affiliation |
      | Endpoint                | organization=Organization/praxis-clinic   | praxis-clinic-directory       |
      | OrganizationAffiliation | primary-organization.name=Praxis%20Health%20Plan | praxis-clinic-affiliation |
      | OrganizationAffiliation | participating-organization.name=Praxis%20Clinic | praxis-clinic-affiliation |
      | OrganizationAffiliation | network.name=Praxis%20Standard%20Network   | praxis-clinic-affiliation     |
      | Location                | _has:InsurancePlan:coverage-area:name=Praxis%20Gold%20PPO | state-of-illinois |
      | Endpoint                | organization.partof=Organization/praxis-health-group | praxis-clinic-directory       |
      | PractitionerRole        | organization.partof=Organization/praxis-health-group | praxis-aisha-internal-medicine |
      | HealthcareService       | organization.partof=Organization/praxis-health-group | praxis-primary-care           |
      | Location                | organization.partof=Organization/praxis-health-group | praxis-clinic-location        |
      | Location                | partof.type=PC                             | praxis-clinic-location        |
      | Location                | partof.organization=Organization/praxis-clinic | praxis-clinic-location        |
      | OrganizationAffiliation | primary-organization.partof=Organization/praxis-health-group | praxis-clinic-affiliation     |
      | OrganizationAffiliation | participating-organization.partof=Organization/praxis-health-group | praxis-clinic-affiliation     |
      | OrganizationAffiliation | network.partof=Organization/praxis-health-group | praxis-clinic-affiliation     |
      | Organization            | partof.type=prvgrp                         | praxis-standard-network       |
      | Organization            | address=200%20Example%20Plaza%5C%2C%20Springfield%5C%2C%20IL%2062701%5C%2C%20US | praxis-health-group |
      | Organization            | partof.address=200%20Example%20Plaza%5C%2C%20Springfield%5C%2C%20IL%2062701%5C%2C%20US | praxis-clinic |
    And the public directory returns these insurance plans:
      | query                                           | plan            |
      | owned-by.name=Praxis%20Health%20Plan            | Praxis Gold PPO |
      | administered-by.name=Praxis%20Health%20Plan     | Praxis Gold PPO |
      | owned-by.partof=Organization/praxis-health-group        | Praxis Gold PPO |
      | administered-by.partof=Organization/praxis-health-group | Praxis Gold PPO |
    And the public formulary has these search matches:
      | type          | query                                                                                                                             | id                    |
      | InsurancePlan | coverage-area=Location/state-of-illinois&coverage-type=DRUGPOL&formulary-coverage=InsurancePlan/praxis-formulary-2026&_include=InsurancePlan:formulary-coverage | praxis-formulary-2026 |
