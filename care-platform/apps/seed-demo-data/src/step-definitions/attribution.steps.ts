import { DataTable, Given } from '@cucumber/cucumber';
import { readFileSync } from 'node:fs';
import { apiClient, FhirResource } from '../support/api-client';
import { repoPath } from '../support/repo-paths';
import { SeedWorld } from '../support/world';

interface GroupFixture extends FhirResource {
  member: {
    entity: { reference: string };
    extension?: { url: string; valueReference: { reference: string } }[];
    inactive: boolean;
  }[];
  extension?: { url: string; valueQuantity?: { value: number } }[];
  managingEntity?: { reference: string };
  quantity: number;
}

function groupFixture(name: string): GroupFixture {
  return JSON.parse(
    readFileSync(repoPath('fixtures/davinci/pdex', name), 'utf8'),
  ) as GroupFixture;
}

Given(
  'the payer HAPI has the Praxis Clinic attribution group for these members:',
  { timeout: 60_000 },
  async function (this: SeedWorld, data: DataTable) {
    const attribution = groupFixture('provider-attribution-group.json');
    const optOut = groupFixture('provider-opt-out-group.json');
    const [attributedTemplate] = attribution.member;
    const [optOutTemplate] = optOut.member;
    attribution.member = [];
    optOut.member = [];
    for (const { memberId, optedOut } of data.hashes()) {
      const coverage = await apiClient.findClaimHistoryCoverage(memberId);
      const entity = { reference: coverage.beneficiary.reference };
      attribution.managingEntity = coverage.payor;
      if (optedOut === 'true') {
        optOut.member.push({ ...optOutTemplate, entity });
      } else {
        attribution.member.push({
          ...attributedTemplate,
          entity,
          extension: attributedTemplate.extension?.map((extension) =>
            extension.url.endsWith('/ext-coverageReference')
              ? {
                  ...extension,
                  valueReference: {
                    reference: `Coverage/${coverage.coverageId}`,
                  },
                }
              : extension,
          ),
        });
      }
    }
    attribution.quantity = attribution.member.length;
    optOut.quantity = optOut.member.length;
    const count = attribution.extension?.find(
      (extension) => extension.valueQuantity,
    );
    if (count?.valueQuantity) count.valueQuantity.value = optOut.quantity;
    await apiClient.putPayerResource(optOut);
    await apiClient.putPayerResource(attribution);
    this.log(
      `${attribution.quantity} attributed; ${optOut.quantity} opted out`,
    );
  },
);
