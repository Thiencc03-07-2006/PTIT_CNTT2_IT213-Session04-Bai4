package com.example.incident.dto;

public record IncidentExtraction(
        String driverName,
        String vehicleNumber,
        String incidentType,
        String description,
        String location,
        String incidentTime
) {
}