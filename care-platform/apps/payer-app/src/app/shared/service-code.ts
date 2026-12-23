const CODE_SYSTEM_LABELS: Record<string, string> = {
  'http://www.ama-assn.org/go/cpt': 'CPT',
  'https://www.cms.gov/Medicare/Coding/HCPCSReleaseCodeSets': 'HCPCS',
  'http://www.cms.gov/Medicare/Coding/HCPCSReleaseCodeSets': 'HCPCS',
  'http://snomed.info/sct': 'SNOMED CT',
  'http://loinc.org': 'LOINC',
};

export function serviceCodeLabel(
  system: string | null | undefined,
  code: string | null | undefined,
): string {
  if (!code) return '';
  const label = system ? CODE_SYSTEM_LABELS[system] : undefined;
  return label ? `${label} ${code}` : code;
}
