package io.github.samarthshubham.payer.interop;

import ca.uhn.fhir.rest.annotation.IdParam;
import ca.uhn.fhir.rest.annotation.Read;
import ca.uhn.fhir.rest.annotation.Search;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.exceptions.FhirClientConnectionException;
import ca.uhn.fhir.rest.server.IResourceProvider;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import ca.uhn.fhir.rest.server.exceptions.ResourceGoneException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnclassifiedServerFailureException;
import io.github.samarthshubham.payer.config.JwtConfig;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleType;
import org.hl7.fhir.r4.model.CanonicalType;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.Coverage;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.ExplanationOfBenefit;
import org.hl7.fhir.r4.model.IdType;
import org.hl7.fhir.r4.model.MedicationDispense;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;

public class PatientAccessProvider implements IResourceProvider {
  private final IGenericClient store;
  private final Class<? extends Resource> type;
  private final PatientAccessCatalog.Specification specification;

  PatientAccessProvider(
      IGenericClient store,
      Class<? extends Resource> type,
      PatientAccessCatalog.Specification specification) {
    this.store = store;
    this.type = type;
    this.specification = specification;
  }

  @Override
  public Class<? extends Resource> getResourceType() {
    return type;
  }

  @Read
  public Resource read(@IdParam IdType id) {
    String member = member();
    Resource resource = fromStore(() -> store.read(type, id.getIdPart()));
    requireMember(resource, member);
    return resource;
  }

  @Search(allowUnknownParams = true)
  public Bundle search(RequestDetails request) {
    String member = member();
    Map<String, String[]> query = new LinkedHashMap<>(request.getParameters());
    query.remove("_format");
    query.remove("_pretty");
    for (var entry : query.entrySet()) {
      boolean valid =
          switch (entry.getKey()) {
            case "_count", "_offset" ->
                entry.getValue().length == 1 && entry.getValue()[0].matches("[0-9]{1,9}");
            case "_revinclude" ->
                Arrays.stream(entry.getValue())
                    .allMatch(specification.allowedRevIncludes()::contains);
            default -> specification.parameters().containsKey(entry.getKey());
          };
      if (!valid) throw new InvalidRequestException("Unsupported member search parameter");
    }
    int offset = PublicPayerResourceProvider.getInt(query, "_offset", 0);
    int count = Math.min(100, PublicPayerResourceProvider.getInt(query, "_count", 50));
    query.put("_offset", new String[] {Integer.toString(offset)});
    query.put("_count", new String[] {Integer.toString(count)});
    String name = type.getSimpleName();
    String compartment = type == Patient.class ? "_id" : "patient";
    String value = type == Patient.class ? member : "Patient/" + member;
    query.put(compartment, new String[] {value});
    String url = PublicPayerResourceProvider.searchUrl(name, indexedQuery(query));
    Bundle source = fromStore(() -> store.search().byUrl(url).returnBundle(Bundle.class).execute());
    Bundle result = new Bundle().setType(BundleType.SEARCHSET);
    String base = request.getFhirServerBase() + "/" + name;
    result.addLink().setRelation("self").setUrl(PublicPayerResourceProvider.searchUrl(base, query));
    for (var entry : source.getEntry()) {
      Resource r = entry.getResource();
      if (entry.getSearch().getMode() == Bundle.SearchEntryMode.INCLUDE) {
        if (r instanceof Provenance provenance && provenanceVisible(provenance, member)) {
          result
              .addEntry()
              .setFullUrl(
                  request.getFhirServerBase() + "/Provenance/" + r.getIdElement().getIdPart())
              .setResource(r)
              .getSearch()
              .setMode(Bundle.SearchEntryMode.INCLUDE);
        }
        continue;
      }
      requireMember(r, member);
      result
          .addEntry()
          .setFullUrl(base + "/" + r.getIdElement().getIdPart())
          .setResource(r)
          .getSearch()
          .setMode(Bundle.SearchEntryMode.MATCH);
    }
    if (source.hasTotal()) result.setTotal(source.getTotal());
    if (offset > 0 && count > 0)
      PublicPayerResourceProvider.addPage(
          result, base, query, "previous", Math.max(0, offset - count));
    if (source.getLink("next") != null && result.hasEntry())
      PublicPayerResourceProvider.addPage(
          result, base, query, "next", (long) offset + result.getEntry().size());
    return result;
  }

  private Map<String, String[]> indexedQuery(Map<String, String[]> query) {
    if (type != ExplanationOfBenefit.class) return query;

    // HAPI indexes the canonical and canonical|version as different URI values.
    var indexed = new LinkedHashMap<>(query);
    var requested =
        Arrays.stream(query.getOrDefault("_profile", new String[0]))
            .map(
                filters ->
                    Arrays.stream(filters.split(",", -1))
                        .flatMap(specification::profileForms)
                        .collect(Collectors.joining(",")));
    String allowed = specification.indexedProfiles().collect(Collectors.joining(","));
    indexed.put("_profile", Stream.concat(requested, Stream.of(allowed)).toArray(String[]::new));
    return indexed;
  }

  private static String member() {
    var jwt = ScopeInterceptor.currentToken();
    String id = jwt == null ? null : jwt.getClaimAsString(JwtConfig.PATIENT_CLAIM);
    if (id == null || !id.matches("[A-Za-z0-9.-]{1,64}")) throw forbidden();
    return id;
  }

  private void requireMember(Resource resource, String member) {
    if (!type.isInstance(resource) || !belongsTo(resource, member)) throw forbidden();
    if (resource instanceof ExplanationOfBenefit
        && resource.getMeta().getProfile().stream()
            .filter(CanonicalType::hasValue)
            .map(CanonicalType::getValueAsString)
            .noneMatch(profile -> specification.indexedProfiles().anyMatch(profile::equals))) {
      throw new ResourceNotFoundException("Member benefit not found");
    }
  }

  private boolean belongsTo(Resource resource, String member) {
    if (resource instanceof Patient patient) {
      return member.equals(patient.getIdElement().getIdPart());
    }
    Reference reference =
        switch (resource) {
          case Coverage r -> r.getBeneficiary();
          case ExplanationOfBenefit r -> r.getPatient();
          case Condition r -> r.getSubject();
          case Encounter r -> r.getSubject();
          case Observation r -> r.getSubject();
          case MedicationDispense r -> r.getSubject();
          default -> null;
        };
    if (reference == null) return false;
    var id = reference.getReferenceElement();
    return "Patient".equals(id.getResourceType())
        && member.equals(id.getIdPart())
        && (!id.hasBaseUrl() || id.getBaseUrl().equals(store.getServerBase()));
  }

  private boolean provenanceVisible(Provenance provenance, String member) {
    return provenance.hasTarget()
        && provenance.getTarget().stream().allMatch(target -> targetVisible(target, member));
  }

  private boolean targetVisible(Reference target, String member) {
    var id = target.getReferenceElement();
    if (!id.hasResourceType()
        || !id.hasIdPart()
        || (id.hasBaseUrl() && !id.getBaseUrl().equals(store.getServerBase()))) return false;
    if ("Patient".equals(id.getResourceType())) return member.equals(id.getIdPart());
    try {
      Resource resource =
          (Resource) store.read().resource(id.getResourceType()).withId(id.getIdPart()).execute();
      return belongsTo(resource, member);
    } catch (BaseServerResponseException e) {
      return false;
    }
  }

  private static long matches(Bundle bundle) {
    return bundle.getEntry().stream()
        .filter(entry -> entry.getSearch().getMode() == Bundle.SearchEntryMode.MATCH)
        .count();
  }

  private static ForbiddenOperationException forbidden() {
    return new ForbiddenOperationException("Member access denied");
  }

  private static <T> T fromStore(Supplier<T> call) {
    try {
      return call.get();
    } catch (ResourceNotFoundException | ResourceGoneException ex) {
      throw new ResourceNotFoundException("Member resource not found");
    } catch (InvalidRequestException ex) {
      throw new InvalidRequestException("Invalid member resource query");
    } catch (FhirClientConnectionException ex) {
      throw new UnclassifiedServerFailureException(503, "Member data store unavailable");
    } catch (BaseServerResponseException ex) {
      throw new UnclassifiedServerFailureException(502, "Member data store returned an error");
    }
  }
}
