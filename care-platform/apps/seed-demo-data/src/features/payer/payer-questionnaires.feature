Feature: Seed payer — DTR questionnaire packages

  The DTR documentation forms Praxis Health Plan asks for on the orders that
  need prior authorization with documentation (docs/11 §6), whose
  Questionnaires, Libraries and ValueSets payer-terminology.feature loads from
  terminology/. payer-api's $questionnaire-package has to find each form from
  its order code, for a member payer-members.feature seeded.

  Background: payer-api knows the seed client
    Given the seed has a payer-api system token

  Scenario: Find the DTR questionnaire for each order
    Then payer-api returns these questionnaire packages for member "PHP-10002":
      | order                      | system                                                  | code     | questionnaire                                                                   |
      | MRI lumbar spine           | http://www.ama-assn.org/go/cpt                          | 72148    | http://praxishealthplan.example/fhir/Questionnaire/mri-lumbar-spine           |
      | Polysomnography            | http://snomed.info/sct                                  | 60554003 | http://praxishealthplan.example/fhir/Questionnaire/polysomnography            |
      | Continuous glucose monitor | http://www.cms.gov/Medicare/Coding/HCPCSReleaseCodeSets | E2103    | http://praxishealthplan.example/fhir/Questionnaire/continuous-glucose-monitor |
      | Echocardiogram             | http://snomed.info/sct                                  | 40701008 | http://praxishealthplan.example/fhir/Questionnaire/echocardiogram             |
      | CBC                        | http://loinc.org                                        | 58410-2  |                                                                                 |
