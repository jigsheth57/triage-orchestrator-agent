package com.healthcare.demo.triage;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Simple readiness probe target: answers once the app can serve requests. */
@RestController
public class ReadinessController {

    @GetMapping("/readiness")
    public String readiness() {
        return "ready";
    }
}
