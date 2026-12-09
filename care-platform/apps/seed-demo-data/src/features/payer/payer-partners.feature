Feature: Seed payer — partner payers for Payer-to-Payer exchange

  Northwind Mutual is the new payer in the Payer-to-Payer demo. payer-api
  registers its northwind-mutual client under this payer identifier, and a
  member match records the member's consent against this Organization.

  Scenario: Seed Northwind Mutual
    Given partner payer "NWM01" named "Northwind Mutual" with identifier system "http://northwind-mutual.example/fhir/identifier/payer-id" is in the payer HAPI
