Feature: Seed payer — member claims history

  Load one historical outpatient ExplanationOfBenefit for each demo member.
  Claims belong to the member coverage in the payer HAPI, including the
  member whose coverage has since ended.

  Scenario Outline: Load a historical claim for <memberId>
    Given claim history source "<source>" is loaded for payer member "<memberId>" <days> days after enrollment

    Examples:
      | memberId  | source             | days |
      | PHP-10001 | outpatient-01.json | 265  |
      | PHP-10002 | outpatient-02.json | 252  |
      | PHP-10003 | outpatient-03.json | 287  |
      | PHP-10004 | outpatient-04.json | 305  |
      | PHP-10005 | outpatient-05.json | 318  |
      | PHP-10006 | outpatient-06.json | 330  |
      | PHP-10007 | outpatient-07.json | 342  |
      | PHP-10008 | outpatient-08.json | 195  |
