package io.github.samarthshubham.clinic.dto;

public record MessageActor(Side side, String id, String name) {

  public enum Side {
    PATIENT,
    CARE_TEAM
  }

  public static MessageActor patient(String patientId, String name) {
    return new MessageActor(Side.PATIENT, patientId, name);
  }

  public static MessageActor careTeam(String practitionerId, String name) {
    return new MessageActor(Side.CARE_TEAM, practitionerId, name);
  }

  public boolean isPatient() {
    return side == Side.PATIENT;
  }
}
