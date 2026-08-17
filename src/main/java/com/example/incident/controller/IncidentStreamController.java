package com.example.incident.controller;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping("/api/v1/incident")
@RequiredArgsConstructor
@Slf4j
public class IncidentStreamController {

    private final ChatModel chatModel;

    @GetMapping(
            value = "/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    public Flux<String> streamIncident(
            @RequestParam String rawMessage,
            @RequestParam(defaultValue = "0.5") double temp,
            @RequestParam(defaultValue = "1000") int maxTokens
    ) {

        log.info(
                "Received incident stream request. rawMessageLength={}, temperature={}, maxTokens={}",
                rawMessage.length(),
                temp,
                maxTokens
        );

        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .temperature(temp)
                .maxTokens(maxTokens)
                .build();

        Prompt prompt = new Prompt(
                """
                Bạn là AI phân tích sự cố Logistics.

                Hãy phân tích tin nhắn sự cố sau:

                %s

                Hãy trả lời rõ ràng, chính xác và ngắn gọn.
                """.formatted(rawMessage),
                options
        );

        log.info("Starting AI streaming response");

        return chatModel.stream(prompt)
                .map(ChatResponse::getResult)
                .map(result -> result.getOutput().getText())
                .filter(text -> text != null && !text.isBlank())
                .doOnNext(text ->
                        log.debug(
                                "Streaming chunk received. chunkLength={}, content={}",
                                text.length(),
                                text
                        )
                )
                .doOnComplete(() ->
                        log.info("AI streaming response completed successfully")
                )
                .doOnError(error ->
                        log.error(
                                "AI streaming response failed: {}",
                                error.getMessage(),
                                error
                        )
                );
    }
}