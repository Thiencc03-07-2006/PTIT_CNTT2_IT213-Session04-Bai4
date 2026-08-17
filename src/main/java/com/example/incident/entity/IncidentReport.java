package com.example.incident.entity;

import jakarta.persistence.*;
import lombok.Getter;

import java.time.LocalDateTime;

@Getter
@Entity
@Table(name = "incident_reports")
public class IncidentReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String driverName;

    @Column(nullable = false)
    private String vehicleNumber;

    @Column(nullable = false)
    private String incidentType;

    @Column(columnDefinition = "TEXT")
    private String description;

    private String location;

    private LocalDateTime incidentTime;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(nullable = false)
    private LocalDateTime updatedAt;

    protected IncidentReport() {
        // Required by JPA
    }

    public IncidentReport(
            String driverName,
            String vehicleNumber,
            String incidentType,
            String description,
            String location,
            LocalDateTime incidentTime
    ) {
        this.driverName = driverName;
        this.vehicleNumber = vehicleNumber;
        this.incidentType = incidentType;
        this.description = description;
        this.location = location;
        this.incidentTime = incidentTime;
    }

    @PrePersist
    protected void onCreate() {
        LocalDateTime now = LocalDateTime.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = LocalDateTime.now();
    }

}
