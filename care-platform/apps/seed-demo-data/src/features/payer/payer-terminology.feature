Feature: Seed payer — terminology and conformance resources

  PAS binds claim lines, diagnoses and attachment types to specific vocabularies.
  Load the demo billing-code fragments and the complete published code systems
  used by DTR and PAS into the payer HAPI's native terminology index. Install
  limited PAS demo ValueSet expansions where the canonical is missing, then PUT
  every ValueSet, Library and Questionnaire under terminology/ by its id, so a
  rerun with unchanged files leaves the payer HAPI as it is.

  Scenario: Seed the demo code systems
    Given the payer HAPI has the terminology fixtures
