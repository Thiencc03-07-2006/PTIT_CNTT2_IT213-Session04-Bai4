package com.example.incident.service;

import com.example.incident.dto.IncidentExtraction;
import com.example.incident.entity.IncidentReport;
import com.example.incident.repository.IncidentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@Slf4j
public class IncidentETLService {

    private final ChatModel chatModel;
    private final IncidentRepository repository;

    private static final Pattern MARKDOWN_CODE_BLOCK =
            Pattern.compile("^\\s*```(?:json)?\\s*|\\s*```\\s*$",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern VEHICLE_NUMBER_PATTERN =
            Pattern.compile(
                    "^\\d{2}[A-Z]{1,2}[-.]?\\d{4,6}$",
                    Pattern.CASE_INSENSITIVE
            );

    private static final DateTimeFormatter DATE_TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Transactional
    public IncidentReport processReport(String rawMessage) {

        log.info(
                "Starting incident ETL. rawMessageLength={}",
                rawMessage == null ? 0 : rawMessage.length()
        );

        try {
            // =====================================================
            // 1. Validate input
            // =====================================================

            if (rawMessage == null || rawMessage.isBlank()) {
                throw new IllegalArgumentException(
                        "Raw incident message must not be blank"
                );
            }

            // =====================================================
            // 2. Create converter
            // =====================================================

            BeanOutputConverter<IncidentExtraction> converter =
                    new BeanOutputConverter<>(IncidentExtraction.class);

            // =====================================================
            // 3. Create prompt
            // =====================================================

            String promptText = """
                    Phân tích tin nhắn sự cố của tài xế dưới đây.

                    Hãy trích xuất các thông tin:
                    - driverName: tên tài xế
                    - vehicleNumber: biển số xe
                    - incidentType: loại sự cố
                    - description: mô tả sự cố
                    - location: địa điểm xảy ra sự cố
                    - incidentTime: thời gian xảy ra sự cố theo format yyyy-MM-dd HH:mm:ss

                    Chỉ trả về JSON.
                    Không giải thích.
                    Không thêm markdown code block.

                    Tin nhắn sự cố:
                    %s
                    """.formatted(rawMessage);

            Prompt prompt = new Prompt(promptText);

            // =====================================================
            // 4. Call AI
            // =====================================================

            String rawResponse = chatModel
                    .call(prompt)
                    .getResult()
                    .getOutput()
                    .getText();

            // =====================================================
            // 5. Clean AI response
            // =====================================================

            String cleanedResponse = cleanAiResponse(rawResponse);

            log.debug(
                    "AI response cleaned successfully. responseLength={}",
                    cleanedResponse.length()
            );

            // =====================================================
            // 6. Parse JSON -> DTO
            // =====================================================

            IncidentExtraction extraction =
                    converter.convert(cleanedResponse);

            if (extraction == null) {
                throw new IllegalArgumentException(
                        "AI returned null extraction result"
                );
            }

            log.info(
                    "AI parsing successful. driverName={}, vehicleNumber={}, incidentType={}",
                    extraction.driverName(),
                    extraction.vehicleNumber(),
                    extraction.incidentType()
            );

            // =====================================================
            // 7. Defensive Validation
            // =====================================================

            validateExtraction(extraction);

            log.info(
                    "Defensive validation successful. driverName={}, vehicleNumber={}",
                    extraction.driverName(),
                    extraction.vehicleNumber()
            );

            // =====================================================
            // 8. Convert incidentTime
            // =====================================================

            LocalDateTime incidentTime =
                    parseIncidentTime(extraction.incidentTime());

            // =====================================================
            // 9. DTO -> Entity
            // =====================================================

            IncidentReport entity = new IncidentReport(
                    extraction.driverName(),
                    extraction.vehicleNumber(),
                    extraction.incidentType(),
                    extraction.description(),
                    extraction.location(),
                    incidentTime
            );

            // =====================================================
            // 10. Save database
            // =====================================================

            IncidentReport savedEntity =
                    repository.save(entity);

            log.info(
                    "Incident ETL completed successfully. id={}, driverName={}, vehicleNumber={}",
                    savedEntity.getId(),
                    savedEntity.getDriverName(),
                    savedEntity.getVehicleNumber()
            );

            return savedEntity;

        } catch (Exception ex) {

            log.error(
                    "Incident ETL failed. rawMessageLength={}, errorType={}, errorMessage={}",
                    rawMessage == null ? 0 : rawMessage.length(),
                    ex.getClass().getSimpleName(),
                    ex.getMessage(),
                    ex
            );

            /*
             * Không nuốt exception.
             *
             * RuntimeException sẽ được Spring Transaction Manager
             * sử dụng để rollback transaction.
             */
            throw ex;
        }
    }

    /**
     * Loại bỏ markdown code block mà LLM có thể thêm vào JSON.
     *
     * Ví dụ:
     *
     * ```json
     * {
     *   "driverName": "Nguyen Van A"
     * }
     * ```
     *
     * sẽ trở thành:
     *
     * {
     *   "driverName": "Nguyen Van A"
     * }
     */
    private String cleanAiResponse(String response) {

        if (response == null || response.isBlank()) {
            throw new IllegalArgumentException(
                    "AI response must not be empty"
            );
        }

        String cleaned = response.trim();

        cleaned = MARKDOWN_CODE_BLOCK
                .matcher(cleaned)
                .replaceAll("")
                .trim();

        if (cleaned.isBlank()) {
            throw new IllegalArgumentException(
                    "AI response is empty after cleaning"
            );
        }

        return cleaned;
    }

    /**
     * Defensive validation cho dữ liệu AI.
     *
     * Không tin tưởng tuyệt đối output của LLM,
     * kể cả khi JSON có format hợp lệ.
     */
    private void validateExtraction(IncidentExtraction dto) {

        // driverName
        if (dto.driverName() == null ||
                dto.driverName().isBlank()) {

            throw new IllegalArgumentException(
                    "driverName must not be blank"
            );
        }

        // vehicleNumber
        if (dto.vehicleNumber() == null ||
                dto.vehicleNumber().isBlank()) {

            throw new IllegalArgumentException(
                    "vehicleNumber must not be blank"
            );
        }

        String normalizedVehicleNumber =
                dto.vehicleNumber()
                        .replace(" ", "")
                        .toUpperCase();

        if (!VEHICLE_NUMBER_PATTERN
                .matcher(normalizedVehicleNumber)
                .matches()) {

            throw new IllegalArgumentException(
                    "Invalid vehicleNumber format: "
                            + dto.vehicleNumber()
            );
        }

        // incidentType
        if (dto.incidentType() == null ||
                dto.incidentType().isBlank()) {

            throw new IllegalArgumentException(
                    "incidentType must not be blank"
            );
        }

        // description
        if (dto.description() == null ||
                dto.description().isBlank()) {

            throw new IllegalArgumentException(
                    "description must not be blank"
            );
        }

        // incidentTime
        if (dto.incidentTime() == null ||
                dto.incidentTime().isBlank()) {

            throw new IllegalArgumentException(
                    "incidentTime must not be blank"
            );
        }

        // location có thể nullable theo Entity
        if (dto.location() != null &&
                dto.location().length() > 255) {

            throw new IllegalArgumentException(
                    "location must not exceed 255 characters"
            );
        }
    }

    /**
     * Parse thời gian AI trả về.
     */
    private LocalDateTime parseIncidentTime(String value) {

        try {
            return LocalDateTime.parse(
                    value.trim(),
                    DATE_TIME_FORMATTER
            );

        } catch (DateTimeParseException ex) {

            throw new IllegalArgumentException(
                    "Invalid incidentTime format: "
                            + value
                            + ". Expected: yyyy-MM-dd HH:mm:ss",
                    ex
            );
        }
    }
}
