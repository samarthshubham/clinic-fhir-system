export interface PatientListItem {
  id: string;
  name: string;
  gender: 'male' | 'female' | 'other' | 'unknown';
  dob: string; // ISO date e.g. "1980-05-15"
  lastEncounter?: string; // ISO date
  status: 'active' | 'inactive';
}
