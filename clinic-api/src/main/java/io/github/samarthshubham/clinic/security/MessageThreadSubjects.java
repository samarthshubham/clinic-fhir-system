package io.github.samarthshubham.clinic.security;

import java.util.Optional;

public interface MessageThreadSubjects {

  Optional<String> patientIdOfThread(String threadId);
}
