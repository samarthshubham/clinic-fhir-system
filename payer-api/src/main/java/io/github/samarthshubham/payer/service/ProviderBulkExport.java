package io.github.samarthshubham.payer.service;

import ca.uhn.fhir.rest.server.exceptions.ForbiddenOperationException;
import ca.uhn.fhir.rest.server.exceptions.ResourceNotFoundException;
import ca.uhn.fhir.rest.server.exceptions.UnclassifiedServerFailureException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.samarthshubham.payer.security.SmartScope;
import io.github.samarthshubham.payer.service.AuditEventService.InteropAudit;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.hl7.fhir.r4.model.Group;
import org.springframework.stereotype.Service;

@Service
public class ProviderBulkExport {
  private static final int MAX_JOBS = 256;
  private static final Duration RETENTION = Duration.ofHours(24);
  private final ProviderAttribution attribution;
  private final HapiBulkExportClient hapi;
  private final AuditEventService audits;
  private final ObjectMapper mapper;
  private final Clock clock;
  private final Map<String, Job> jobs = new ConcurrentHashMap<>();

  public ProviderBulkExport(
      ProviderAttribution attribution,
      HapiBulkExportClient hapi,
      AuditEventService audits,
      ObjectMapper mapper,
      Clock clock) {
    this.attribution = attribution;
    this.hapi = hapi;
    this.audits = audits;
    this.mapper = mapper;
    this.clock = clock;
  }

  public String groupId(String clientId) {
    return attribution.groupId(clientId);
  }

  public Group group(String clientId, String groupId) {
    return attribution.authorizedGroup(clientId, groupId);
  }

  public String launch(
      String clientId,
      String groupId,
      List<SmartScope> scopes,
      ProviderExportRequest request,
      String publicRequest) {
    var cohort = request.cohort(ProviderAttribution.members(group(clientId, groupId)));
    List<String> types = request.types(scopes);
    var parameters = request.upstream(cohort, types);
    String id = UUID.randomUUID().toString();
    Job job =
        new Job(
            clientId,
            groupId,
            publicRequest,
            Set.copyOf(cohort),
            types,
            clock.instant(),
            request.rejectedPatients(cohort));
    synchronized (jobs) {
      jobs.values().removeIf(this::expired);
      if (jobs.size() >= MAX_JOBS) {
        throw new UnclassifiedServerFailureException(503, "Provider export capacity reached");
      }
      jobs.put(id, job);
    }
    try {
      // Freeze the authorized patients in the job input. The HAPI Group job would
      // resolve its mutable membership asynchronously after this check.
      job.upstreamId = cohort.isEmpty() ? null : hapi.launch(parameters);
      audits.record(new InteropAudit("Group/$export", id, clientId, 202, List.copyOf(cohort)));
      return id;
    } catch (RuntimeException e) {
      jobs.remove(id, job);
      throw e;
    }
  }

  public Status status(
      String clientId, String groupId, List<SmartScope> scopes, String id, String fileUrl) {
    Job job = authorizedJob(clientId, groupId, scopes, id);
    var progress =
        job.upstreamId == null
            ? new HapiBulkExportClient.Progress(job.started, List.of(), null)
            : hapi.poll(job.upstreamId);
    if (progress.time() == null) {
      return new Status(null, progress.retryAfter());
    }
    ObjectNode manifest =
        mapper
            .createObjectNode()
            .put("transactionTime", progress.time().toString())
            .put("request", job.request)
            .put("requiresAccessToken", true);
    var output = manifest.putArray("output");
    var errors = manifest.putArray("error");
    if (job.rejectedPatients > 0) {
      errors.addObject().put("type", "OperationOutcome").put("url", fileUrl + "errors");
    }
    for (int i = 0; i < progress.files().size(); i++) {
      var file = progress.files().get(i);
      if (!job.types.contains(file.type())) {
        throw HapiBulkExportClient.unavailable();
      }
      output.addObject().put("type", file.type()).put("url", fileUrl + i);
    }
    job.files = progress.files();
    return new Status(manifest, null);
  }

  public void cancel(String clientId, String groupId, List<SmartScope> scopes, String id) {
    Job job = authorizedJob(clientId, groupId, scopes, id);
    if (job.upstreamId != null) {
      hapi.cancel(job.upstreamId);
    }
    jobs.remove(id, job);
  }

  public void downloadErrors(
      String clientId, String groupId, List<SmartScope> scopes, String id, OutputStream output)
      throws IOException {
    Job job = authorizedJob(clientId, groupId, scopes, id);
    if (job.rejectedPatients == 0) {
      throw missing();
    }
    ObjectNode outcome = mapper.createObjectNode().put("resourceType", "OperationOutcome");
    outcome
        .putArray("issue")
        .addObject()
        .put("severity", "warning")
        .put("code", "not-found")
        .put(
            "diagnostics",
            job.rejectedPatients
                + " requested patient references were unavailable for this export");
    output.write(mapper.writeValueAsBytes(outcome));
    output.write('\n');
  }

  public void download(
      String clientId,
      String groupId,
      List<SmartScope> scopes,
      String id,
      int index,
      OutputStream output)
      throws IOException {
    Job job = authorizedJob(clientId, groupId, scopes, id);
    var files = job.files;
    if (index < 0 || index >= files.size()) {
      throw missing();
    }
    var file = files.get(index);
    try (var reader =
        new BufferedReader(
            new InputStreamReader(hapi.file(file.binaryId()), StandardCharsets.UTF_8))) {
      for (String line; (line = reader.readLine()) != null; ) {
        if (!(mapper.readTree(line) instanceof ObjectNode resource)
            || !file.type().equals(resource.path("resourceType").asText())) {
          throw HapiBulkExportClient.unavailable();
        }
        String subject = subject(resource, file.type());
        if (subject == null || subject.isBlank()) {
          throw HapiBulkExportClient.unavailable();
        }
        if (!job.members.contains(subject)) {
          continue;
        }
        if ("ExplanationOfBenefit".equals(file.type()) && !ProviderClaimExport.project(resource)) {
          continue;
        }
        output.write(mapper.writeValueAsBytes(resource));
        output.write('\n');
      }
    }
  }

  private Job authorizedJob(String clientId, String groupId, List<SmartScope> scopes, String id) {
    Job job = jobs.get(id);
    if (job == null
        || expired(job)
        || !job.clientId.equals(clientId)
        || !job.groupId.equals(groupId)) {
      throw missing();
    }
    if (job.types.stream().anyMatch(type -> !ProviderExportRequest.canRead(scopes, type))
        || !ProviderAttribution.members(group(clientId, groupId)).containsAll(job.members)) {
      throw new ForbiddenOperationException("Export authorization has changed");
    }
    return job;
  }

  private boolean expired(Job job) {
    return !clock.instant().isBefore(job.started.plus(RETENTION));
  }

  private static ResourceNotFoundException missing() {
    return new ResourceNotFoundException("Export job or file is unavailable");
  }

  private static String subject(ObjectNode resource, String type) {
    String reference =
        switch (type) {
          case "Patient" -> resource.path("id").textValue();
          case "Coverage" -> resource.path("beneficiary").path("reference").textValue();
          case "ExplanationOfBenefit" -> resource.path("patient").path("reference").textValue();
          default -> resource.path("subject").path("reference").textValue();
        };
    if ("Patient".equals(type) && reference != null && !reference.isBlank()) {
      return "Patient/" + reference;
    }
    return reference;
  }

  public record Status(ObjectNode manifest, String retryAfter) {}

  private static final class Job {
    private final String clientId;
    private final String groupId;
    private final String request;
    private final Set<String> members;
    private final List<String> types;
    private final Instant started;
    private final long rejectedPatients;
    private volatile String upstreamId;
    private volatile List<HapiBulkExportClient.File> files = List.of();

    private Job(
        String clientId,
        String groupId,
        String request,
        Set<String> members,
        List<String> types,
        Instant started,
        long rejectedPatients) {
      this.clientId = clientId;
      this.groupId = groupId;
      this.request = request;
      this.members = members;
      this.types = types;
      this.started = started;
      this.rejectedPatients = rejectedPatients;
    }
  }
}
