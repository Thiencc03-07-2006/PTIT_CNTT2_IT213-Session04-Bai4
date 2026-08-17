package com.example.incident.controller;

import com.example.incident.entity.IncidentReport;
import com.example.incident.service.IncidentETLService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/incidents")
@RequiredArgsConstructor
public class IncidentController {

    private final IncidentETLService incidentETLService;

    @PostMapping("/process")
    public IncidentReport process(
            @RequestBody String rawMessage
    ) {
        return incidentETLService.processReport(rawMessage);
    }
}