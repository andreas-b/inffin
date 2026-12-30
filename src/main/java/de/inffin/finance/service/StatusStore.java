package de.inffin.finance.service;

import de.inffin.finance.model.StageStatus;
import org.springframework.stereotype.Service;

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

    public void add(StageStatus status) {
        statuses.add(0, status);
        while (statuses.size() > 500) {
            statuses.remove(statuses.size() - 1);
        }
    }

    public List<StageStatus> all() {
        synchronized (statuses) {
            return new ArrayList<>(statuses);
        }
    }

    public void markScan() { lastScan.set(Instant.now()); }
    public Instant lastScan() { return lastScan.get(); }
    public void setLastRunMessage(String msg) { lastRunMessage.set(msg); }
    public String lastRunMessage() { return lastRunMessage.get(); }
}
