package com.healthcare.demo.triage;

import com.healthcare.demo.triage.a2a.PharmacistA2AClientTool;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@RestController
@RequestMapping("/api/triage")
public class TriageController {

    /** Evaluations can exceed the platform router's HTTP timeout (60s), so the UI submits a job and polls. */
    private static final Duration JOB_TTL = Duration.ofMinutes(30);

    private static final class Job {
        final Instant createdAt = Instant.now();
        volatile String status = "RUNNING";
        volatile String result;
        volatile String error;
    }

    private final ChatClient chatClient;
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    public TriageController(ChatClient.Builder chatClientBuilder, PharmacistA2AClientTool pharmacistA2ATool) {
        this.chatClient = chatClientBuilder
                .defaultSystem("""
                    You are a Clinical Triage Orchestration Agent.
                    When a physician submits a treatment plan involving medications,
                    you MUST ALWAYS delegate safety clearance to the Pharmacist Agent using your A2A tool.
                    Provide a well-structured final summary including:
                    1. Patient & Diagnosis
                    2. Pharmacist Safety Clearance (Approved/Rejected)
                    3. Specific Contraindication Warning (if any)
                    4. Suggested Safe Alternative (if rejected)
                    """)
                .defaultTools(pharmacistA2ATool)
                .build();
    }

    public record TriageRequest(String patientId, String diagnosis, String proposedPrescription) {}

    /** Synchronous variant (kept for direct callers; subject to the router timeout). */
    @PostMapping("/evaluate")
    public String evaluateCase(@RequestBody TriageRequest request) {
        return runEvaluation(request);
    }

    /** Asynchronous variant: returns a job id immediately. */
    @PostMapping("/jobs")
    public ResponseEntity<Map<String, String>> submit(@RequestBody TriageRequest request) {
        jobs.values().removeIf(j -> j.createdAt.isBefore(Instant.now().minus(JOB_TTL)));
        String id = UUID.randomUUID().toString();
        Job job = new Job();
        jobs.put(id, job);
        executor.submit(() -> {
            try {
                job.result = runEvaluation(request);
                job.status = "COMPLETED";
            } catch (Exception e) {
                job.error = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                job.status = "FAILED";
            }
        });
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("jobId", id));
    }

    @GetMapping("/jobs/{id}")
    public ResponseEntity<Map<String, Object>> status(@PathVariable String id) {
        Job job = jobs.get(id);
        if (job == null) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", job.status);
        if (job.result != null) body.put("result", job.result);
        if (job.error != null) body.put("error", job.error);
        return ResponseEntity.ok(body);
    }

    private String runEvaluation(TriageRequest request) {
        String prompt = String.format(
            "Patient: %s. Diagnosis: %s. Proposed Medication: %s. Please coordinate safety clearance.",
            request.patientId(), request.diagnosis(), request.proposedPrescription()
        );
        try {
            return ask(prompt);
        } catch (IllegalStateException e) {
            // gpt-oss occasionally emits a malformed tool name (e.g. "...<|channel|>commentary"); one retry succeeds.
            if (e.getMessage() != null && e.getMessage().contains("No ToolCallback found")) {
                return ask(prompt);
            }
            throw e;
        }
    }

    private String ask(String prompt) {
        return chatClient.prompt().user(prompt).call().content();
    }
}
