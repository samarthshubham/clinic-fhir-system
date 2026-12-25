# FHIR Mapping Strategy

All FHIR resources use **R4** (Release 4).

---

## US Core profiles

The mappers set `meta.profile` to the US Core 7.0.0 profile (the version pinned in [11-payer-architecture.md](11-payer-architecture.md#5-implementation-guides)) and fill the elements that profile requires.

| Resource | `meta.profile` | Required elements the mapper fills |
|---|---|---|
| Patient | `http://hl7.org/fhir/us/core/StructureDefinition/us-core-patient` | `identifier` (MRN), `name`, `gender` |
| Practitioner | `…/us-core-practitioner` | `name.family`; `identifier` needs the NPI (see below) |
| Encounter | `…/us-core-encounter` | `class` = `v3-ActCode#AMB`, `type` = SNOMED `308335008` "Patient encounter procedure" |
| Condition | `…/us-core-condition-problems-health-concerns` | `category` = `condition-category#problem-list-item` |
| ServiceRequest | `…/us-core-servicerequest` | `intent` = `order`, `code` |
| Coverage | `…/us-core-coverage` | `beneficiary`, `relationship`, `payor`, member id with type `v2-0203#MB` |
| Organization (payer) | `…/us-core-organization` | `active`, `name` |

Dates without a time (`visitDate`, `onsetDate`, `authoredOn`, coverage periods) are stored at day precision (`2026-05-01`), so the stored value never depends on the server's time zone.

US Core requires at least one `Practitioner.identifier`. Staff practitioners always have the username identifier; a practitioner registered without an NPI is not US Core conformant, and the prior auth submit (E4-S1) rejects orders from one.

The golden fixtures in `fixtures/davinci/provider/` hold the expected mapper output for each profile. The mapper tests compare their output with these files and write it to `clinic-api/target/fhir-out/provider/`.

---

## Patient → FHIR Patient

| Request Field | FHIR Path |
|---|---|
| `firstName` + `lastName` | `Patient.name[0]` (`HumanName`: `family`, `given`) |
| `dateOfBirth` | `Patient.birthDate` |
| `gender` | `Patient.gender` (`AdministrativeGender` enum) |
| `phone` | `Patient.telecom[system=phone]` |
| `email` | `Patient.telecom[system=email]` |
| `mrn` *(optional, generated when missing)* | `Patient.identifier[system=http://praxis.clinic/fhir/identifier/mrn]`, `type` = `v2-0203#MR`, `use` = `usual` |

```java
public Patient toFhir(PatientRequest request) {
    Patient patient = new Patient();
    patient.addName().setFamily(request.lastName()).addGiven(request.firstName());
    patient.setBirthDateElement(new DateType(request.dateOfBirth().toString()));
    patient.setGender(Enumerations.AdministrativeGender.fromCode(request.gender().toLowerCase()));
    if (request.phone() != null)
        patient.addTelecom().setSystem(ContactPoint.ContactPointSystem.PHONE).setValue(request.phone());
    if (request.email() != null)
        patient.addTelecom().setSystem(ContactPoint.ContactPointSystem.EMAIL).setValue(request.email());
    return patient;
}
```

---

## Visit → FHIR Encounter

| Request Field | FHIR Path |
|---|---|
| `patientId` | `Encounter.subject` (Reference `Patient/{id}`) |
| `visitDate` | `Encounter.period.start` |
| `reason` | `Encounter.reasonCode[0].text` |
| `status` | `Encounter.status` (e.g., `"finished"`) |
| *(fixed)* | `Encounter.class` = `AMB`, `Encounter.type[0]` = SNOMED `308335008` |

---

## Order → FHIR ServiceRequest

| Request Field | FHIR Path |
|---|---|
| `patientId` | `ServiceRequest.subject` |
| `encounterId` *(optional)* | `ServiceRequest.encounter` |
| `practitionerId` *(optional)* | `ServiceRequest.requester` |
| `display` | `ServiceRequest.code.text` |
| `codeSystem` + `code` *(optional, both or neither)* | `ServiceRequest.code.coding[0].system` / `.code` |
| `category` | `ServiceRequest.category[0].text` |
| `status` | `ServiceRequest.status` |
| `priority` | `ServiceRequest.priority` |
| `authoredOn` | `ServiceRequest.authoredOn` |
| *(fixed)* | `ServiceRequest.intent` = `order` |
| *(active Coverage)* | `ServiceRequest.insurance[0]` → `Coverage/{id}` |
| *(CRD `order-sign` answer)* | `ServiceRequest.extension[url=http://hl7.org/fhir/us/davinci-crd/StructureDefinition/ext-coverage-information]` as payer-api returned it in `systemActions` → response `coverage` |
| *(CRD cards)* | `ServiceRequest.extension[url=http://praxis.clinic/fhir/extension/crd-card]`, one per card, with `summary`, `indicator`, `detail`, `source` string sub-extensions → response `cards[]` |

The order worklist reads `ServiceRequest?status=active,completed` with `_include=ServiceRequest:patient`, the QuestionnaireResponses linked by `qr-context`, the stored prior authorization Bundles, the requested CDex Tasks and their document request Flags.

The draft sent to `order-sign` gets the CRD ServiceRequest profile, `status = draft` and a `draft-<hookInstance>` id; the stored order keeps the US Core profile. `appointment-book` sends the draft Appointment (`status = proposed`) and its `coverage-information` is stored on the Appointment. Decision: the draft carries its participants as contained resources (`#patient`, `#practitioner`), because the participant slices of [`profile-appointment-no-order`](https://hl7.org/fhir/us/davinci-crd/2.2.1/en/StructureDefinition-profile-appointment-no-order.html) are discriminated by the resolved actor and `context.appointments` may hold only Appointments. The practitioner participant is typed `PPRF`, in the stored Appointment too. Without a practitioner, the primary performer in the draft is a contained `profile-location` for the clinic (`#location`, managed by `Organization/{clinic.default-org-id}`); it is not stored. Decision: `context.userId` and `prefetch.practitioner` are the Practitioner of the login that books (front desk and administrators included), not the booked practitioner, because [CRD appointment-book](https://hl7.org/fhir/us/davinci-crd/2.2.1/en/hooks.html#appointment-book) says Practitioner and PractitionerRole cover administrative staff and `userId` is the current user. A login with no Practitioner record sends no hook; the booking is saved and the warning is logged.

The schedule searches `Appointment?date=` with `_include=Appointment:patient`. A status change updates `Appointment.status` along booked to arrived, noshow or cancelled, and arrived to fulfilled ([AppointmentStatus](https://hl7.org/fhir/R4/valueset-appointmentstatus.html)).

---

## QuestionnaireResponse (DTR documentation)

`PUT` and `POST .../complete` on `/api/service-requests/{id}/documentation` store one `QuestionnaireResponse` per order in the provider HAPI (`DtrService`, `DocumentationMapper`). Golden output: `fixtures/davinci/dtr/qr-mri-completed.json` and `qr-echocardiogram-completed.json` (reference, attachment and calculated answers and a signature), validated by `ig-validate`.

| Request / source | FHIR Path |
|---|---|
| *(fixed)* | `meta.profile` = `http://hl7.org/fhir/us/davinci-dtr/StructureDefinition/dtr-questionnaireresponse` |
| the order | `extension[qr-context].valueReference` → `ServiceRequest/{id}`. This is the link to the order: the DTR profile forbids `basedOn` (max 0) |
| the patient's active Coverage with the payer | `extension[qr-coverage].valueReference` → `Coverage/{id}` |
| the payer's package response | `extension[intendedUse]` copied from the empty response in the `$questionnaire-package` answer (`withpa` when missing) |
| the package Questionnaire | `questionnaire` = its canonical (`\|version` when it has one) |
| `/documentation` (`PUT`) / `/documentation/complete` | `status` = `in-progress` / `completed` |
| `ServiceRequest.subject` | `subject` |
| signed-in clinician's `practitioner_id` claim (required to save) | `author` → `Practitioner/{id}` |
| *(save time)* | `authored` (UTC) |
| `answers[].linkId` + `values[]` | `item[linkId].answer[].value[x]`, nested in the Questionnaire's groups; unanswered and disabled (`enableWhen`) items are left out |
| answer origin | `item.answer.extension[information-origin]`: `source` = `auto-client` (prefilled from the chart, an `initial` value or a `calculatedExpression`, and unchanged), `override` (prefilled, then changed) or `manual`; `override` and `manual` carry `author.practitioner` |
| `signed: true` on `complete`, when the Questionnaire has `questionnaire-signatureRequired` | `extension[questionnaireresponse-signature].valueSignature`: `type` from the Questionnaire, `when` (UTC), `who` → `Practitioner/{id}` |

A saved response is found again by searching `QuestionnaireResponse?subject=Patient/{id}` and matching `qr-context`, so `GET` and `PUT` reuse it instead of creating another.

---

## Goal → FHIR Goal

| Request field | FHIR path |
|---|---|
| `patientId` | `Goal.subject` |
| `description` | `Goal.description.text` |
| `status` | `Goal.lifecycleStatus` |
| `targetMeasureCode` / `targetMeasureDisplay` | `Goal.target[0].measure.coding[0]` (LOINC) |
| `targetValue` / `targetUnit` | `Goal.target[0].detailQuantity.value` / `.unit`, `.code` (UCUM) |
| `targetComparator` *(optional: `<`, `<=`, `>=`, `>`)* | `Goal.target[0].detailQuantity.comparator` |
| `targetDate` | `Goal.target[0].dueDate` |

A target is stored only when both `targetMeasureCode` and `targetValue` are given (FHIR `gol-1`: a target detail needs a measure), so the other target fields are dropped without them.

---

## Insurance → FHIR Coverage and payer Organization

| Request Field | FHIR Path |
|---|---|
| `patientId` | `Coverage.beneficiary` (Reference `Patient/{id}`) |
| `memberId` | `Coverage.identifier[system=http://praxishealthplan.example/fhir/identifier/member-id]` (type `v2-0203#MB`) and `Coverage.subscriberId` |
| `status` | `Coverage.status` |
| `relationship` *(default `self`)* | `Coverage.relationship.coding[0]` (system `http://terminology.hl7.org/CodeSystem/subscriber-relationship`) |
| `periodStart` / `periodEnd` *(optional)* | `Coverage.period.start` / `.end` |
| `planName` *(optional)* | `Coverage.class[type=plan].value` and `.name` |
| `payerId` + `payerName` | `Coverage.payor[0]`: reference `Organization/{id}`, `identifier` and `display` |

The payer `Organization` is looked up by `identifier=http://praxis.clinic/fhir/identifier/payer|{payerId}` and created when missing:

| Request Field | FHIR Path |
|---|---|
| `payerId` | `Organization.identifier[system=http://praxis.clinic/fhir/identifier/payer]` |
| `payerName` | `Organization.name` |
| *(fixed)* | `Organization.active` = `true`, `Organization.type[0]` = `organization-type#pay` |

The member id system belongs to the payer (`http://praxishealthplan.example/fhir/identifier/member-id`), and the payer HAPI's `Coverage` uses the same identifier, so the two sides match a member by `Coverage.identifier`.

---

## Message → FHIR Communication

US Core has no Communication profile, so messages use base [FHIR R4 Communication](https://hl7.org/fhir/R4/communication.html). Each message, the first one and every reply, is its own `Communication`.

| Field | FHIR Path |
|---|---|
| *(fixed)* | `Communication.status` = `completed` |
| *(fixed)* | `Communication.category[0]` = `http://praxis.clinic/fhir/CodeSystem/message-category#patient-message` |
| patient (token for a patient, `patientId` for staff) | `Communication.subject` → `Patient/{id}`, `display` the patient's name |
| sender (from the access token) | `Communication.sender` → `Patient/{patient_id}` or `Practitioner/{practitioner_id}`, `display` the token's `name` |
| recipient | `Communication.recipient[0]` → `Organization/{clinic.default-org-id}` when the patient writes, `Patient/{id}` when the care team writes |
| `sentAt` | `Communication.sent` |
| `readAt` | `Communication.received`: set the first time the other side opens the conversation |
| `text` | `Communication.payload[0].contentString` |
| `topic` *(first message only)* | `Communication.topic.text` |
| conversation | a reply sets `Communication.inResponseTo[0]` → the first message |
| `status` *(first message only)* | extension `http://praxis.clinic/fhir/extension/thread-status`, `valueCode` `open` or `resolved`; missing means `open` |

R4 has no search parameter for `inResponseTo` or the extension, so clinic-api searches by `category` (and `subject` for one patient) and groups the replies by `inResponseTo` in memory.

---

## Vitals → FHIR Observation

Each vital becomes a **separate Observation** resource. Blood pressure = 2 observations.

### LOINC Codes

| Vital | LOINC Code | Unit |
|---|---|---|
| Blood Pressure (systolic) | `8480-6` | `mm[Hg]` |
| Blood Pressure (diastolic) | `8462-4` | `mm[Hg]` |
| Weight | `29463-7` | `kg` |
| SpO2 | `59408-5` | `%` |

LOINC system URI: `http://loinc.org`

### Field Mapping

| Request Field | FHIR Path |
|---|---|
| `patientId` | `Observation.subject` (Reference `Patient/{id}`) |
| `encounterId` | `Observation.encounter` (Reference `Encounter/{id}`) |
| `effectiveDate` | `Observation.effectiveDateTime` |
| `systolicBp` / `weightKg` / etc. | `Observation.valueQuantity.value` |
| unit (derived from LOINC code) | `Observation.valueQuantity.unit` + `system=http://unitsofmeasure.org` |
| LOINC code (derived from field name) | `Observation.code.coding[0]` |
| (always) | `Observation.status = "final"` |

```java
// ObservationMapper produces one Observation per non-null vital in the request
public List<Observation> toFhirObservations(VitalsRequest request) {
    List<Observation> observations = new ArrayList<>();
    if (request.systolicBp() != null)
        observations.add(build(request, "systolic", request.systolicBp().doubleValue(), effectiveDate));
    if (request.weightKg() != null)
        observations.add(build(request, "weight", request.weightKg(), effectiveDate));
    // ... diastolicBp, spo2Percent
    return observations;
}
```

---

## Why Separate Observations Per Vital?

This is the FHIR standard. Each `Observation` represents one measurable concept with one LOINC code. Storing multiple vitals in one resource violates FHIR semantics and breaks standard FHIR queries like:

```
GET /fhir/Observation?patient=123&code=29463-7   ← weight only
GET /fhir/Observation?patient=123&code=8480-6    ← systolic only
```
