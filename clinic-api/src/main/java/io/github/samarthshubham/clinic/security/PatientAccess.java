package io.github.samarthshubham.clinic.security;

import io.github.samarthshubham.clinic.config.JwtConfig;
import io.github.samarthshubham.clinic.exception.ResourceNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

public class PatientAccess {

  private static final String PATIENT_AUTHORITY = "ROLE_" + Role.PATIENT.name();

  private final MessageThreadSubjects messageThreadSubjects;

  public PatientAccess(MessageThreadSubjects messageThreadSubjects) {
    this.messageThreadSubjects = messageThreadSubjects;
  }

  public boolean isSelf(String patientId) {
    return patientId != null && patientId.equals(currentPatientId());
  }

  /**
   * Throws {@link ResourceNotFoundException} instead of returning false when a patient asks for
   * someone else's conversation, so a patient cannot tell it apart from one that does not exist.
   */
  public boolean ownsThread(String threadId) {
    String patientId = currentPatientId();
    if (patientId == null) {
      return false;
    }
    if (threadId == null
        || messageThreadSubjects.patientIdOfThread(threadId).filter(patientId::equals).isEmpty()) {
      throw new ResourceNotFoundException("Conversation", threadId);
    }
    return true;
  }

  public boolean isPatient() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null
        && authentication.getAuthorities().stream()
            .anyMatch(authority -> PATIENT_AUTHORITY.equals(authority.getAuthority()));
  }

  public String currentPatientId() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return isPatient() && authentication.getPrincipal() instanceof Jwt jwt
        ? jwt.getClaimAsString(JwtConfig.PATIENT_ID_CLAIM)
        : null;
  }
}
