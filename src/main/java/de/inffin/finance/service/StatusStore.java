package de.inffin.finance.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.inffin.finance.model.StageStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class StatusStore {
    private final List<StageStatus> statuses = Collections.synchronizedList(new ArrayList<>());
    private final AtomicReference<Instant> lastScan = new AtomicReference<>();
    private final AtomicReference<String> lastRunMessage = new AtomicReference<>("Noch kein Lauf");
    private final WorkspaceService workspace;
    private final ObjectMapper mapper = new ObjectMapper();

    public StatusStore() {
        this.workspace = null;
    }

    @Autowired
    public StatusStore(WorkspaceService workspace) {
        this.workspace = workspace;
    }

    public void add(StageStatus status) {
        statuses.add(0, status);
        while (statuses.size() > 500) {
            statuses.remove(statuses.size() - 1);
        }
        appendPersistent(status);
    }

    public List<StageStatus> all() {
        synchronized (statuses) {
            return new ArrayList<>(statuses);
        }
    }

    public List<StageStatus> find(String stage, String file, int limit) {
        int max = Math.max(1, Math.min(limit, 200));
        List<StageStatus> out = new ArrayList<>();
        synchronized (statuses) {
            for (StageStatus s : statuses) {
                if (stage != null && !stage.isBlank() && !stage.equals(s.getStage())) continue;
                if (file != null && !file.isBlank() && !file.equals(s.getFile())) continue;
                out.add(s);
                if (out.size() >= max) break;
            }
        }
        return out;
    }

    public void markScan() { lastScan.set(Instant.now()); }
    public Instant lastScan() { return lastScan.get(); }
    public void setLastRunMessage(String msg) { lastRunMessage.set(msg); }
    public String lastRunMessage() { return lastRunMessage.get(); }

    private void appendPersistent(StageStatus status) {
        if (workspace == null) return;
        try {
            Path log = workspace.baseDir().resolve("verarbeitungsprotokoll.jsonl");
            Files.createDirectories(log.getParent());
            ObjectNode n = mapper.createObjectNode();
            n.put("time", status.getTimestamp() != null ? status.getTimestamp().toString() : Instant.now().toString());
            n.put("stage", status.getStage());
            n.put("file", status.getFile());
            n.put("state", status.getState());
            n.put("message", sanitize(status.getMessage()));
            n.put("targetPath", status.getTarget() == null ? "" : status.getTarget());
            Files.writeString(log, mapper.writeValueAsString(n) + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception ignored) {
            // Protokollierung darf Verarbeitung nicht blockieren
        }
    }

    /** REQ-SEC-002 / REQ-APP-006: keine vollständigen IBANs/Beträge/Buchungstexte im Protokoll. */
    static String sanitize(String s) {
        if (s == null) return "";
        String out = s.replaceAll("\\b([A-Z]{2}\\d{2})([A-Z0-9 ]{8,30}?)([A-Z0-9]{4})\\b", "$1****$3");
        out = out.replaceAll("\\b\\d+[.,]\\d{2}\\b", "[betrag]");
        return out;
    }
}
