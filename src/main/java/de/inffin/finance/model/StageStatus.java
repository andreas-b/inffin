package de.inffin.finance.model;

import java.time.Instant;

public class StageStatus {
    private String stage;
    private String file;
    private String state; // OK, FEHLER, KLAERUNG_NOETIG, UEBERSPRUNGEN
    private String message;
    private String target;
    private Instant timestamp;

    public StageStatus() {}

    public StageStatus(String stage, String file, String state, String message, String target) {
        this.stage = stage;
        this.file = file;
        this.state = state;
        this.message = message;
        this.target = target;
        this.timestamp = Instant.now();
    }

    public String getStage() { return stage; }
    public void setStage(String stage) { this.stage = stage; }
    public String getFile() { return file; }
    public void setFile(String file) { this.file = file; }
    public String getState() { return state; }
    public void setState(String state) { this.state = state; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public String getTarget() { return target; }
    public void setTarget(String target) { this.target = target; }
    public Instant getTimestamp() { return timestamp; }
    public void setTimestamp(Instant timestamp) { this.timestamp = timestamp; }
}
