package com.jinsang.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Spring AI 1.0.3의 ChatClient·@Tool(ToolCallingManager) 흐름을 그대로 유지하면서
 * OpenAI Responses API(/v1/responses)를 무상태(store=false)로 호출하는 ChatModel 어댑터.
 */
final class OpenAiResponsesChatModel implements ChatModel {
    private static final int MAX_TOOL_ROUNDS = 4;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final RestClient restClient;
    private final String responsesPath;
    private final String model;
    private final ToolCallingManager toolCallingManager;
    private final ToolCallingChatOptions defaultOptions;

    OpenAiResponsesChatModel(
            String baseUrl,
            String responsesPath,
            String apiKey,
            String model,
            RestClient.Builder restClientBuilder,
            ToolCallingManager toolCallingManager) {
        this.responsesPath = Objects.requireNonNull(responsesPath, "responsesPath");
        this.model = Objects.requireNonNull(model, "model");
        this.toolCallingManager = Objects.requireNonNull(toolCallingManager, "toolCallingManager");
        this.restClient = Objects.requireNonNull(restClientBuilder, "restClientBuilder")
                .baseUrl(Objects.requireNonNull(baseUrl, "baseUrl"))
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + Objects.requireNonNull(apiKey, "apiKey"))
                .build();
        this.defaultOptions = DefaultToolCallingChatOptions.builder()
                .model(this.model)
                .internalToolExecutionEnabled(true)
                .build();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        return callWithRoundLimit(prompt, 0);
    }

    @Override
    public ChatOptions getDefaultOptions() {
        return defaultOptions.copy();
    }

    private ChatResponse callWithRoundLimit(Prompt prompt, int round) {
        if (round >= MAX_TOOL_ROUNDS) {
            throw Judgment.invalid();
        }
        ToolCallingChatOptions options = resolveOptions(prompt);
        List<ToolDefinition> toolDefinitions = toolCallingManager.resolveToolDefinitions(options);
        ChatResponse response = executeSingleTurn(prompt, options, toolDefinitions);

        if (ToolCallingChatOptions.isInternalToolExecutionEnabled(options) && response.hasToolCalls()) {
            ToolExecutionResult executionResult = toolCallingManager.executeToolCalls(prompt, response);
            if (executionResult.returnDirect()) {
                return ChatResponse.builder()
                        .generations(ToolExecutionResult.buildGenerations(executionResult))
                        .build();
            }
            return callWithRoundLimit(new Prompt(executionResult.conversationHistory(), options), round + 1);
        }
        return response;
    }

    private ToolCallingChatOptions resolveOptions(Prompt prompt) {
        if (prompt != null && prompt.getOptions() instanceof ToolCallingChatOptions toolOptions) {
            return toolOptions;
        }
        return (ToolCallingChatOptions) defaultOptions.copy();
    }

    private ChatResponse executeSingleTurn(
            Prompt prompt,
            ToolCallingChatOptions options,
            List<ToolDefinition> toolDefinitions) {
        String requestBody = buildRequestBody(prompt, options, toolDefinitions);
        String responseBody = restClient.post()
                .uri(responsesPath)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(requestBody)
                .retrieve()
                .body(String.class);
        if (responseBody == null || responseBody.isBlank()) {
            throw Judgment.invalid();
        }
        return parseResponse(responseBody);
    }

    private String buildRequestBody(
            Prompt prompt,
            ToolCallingChatOptions options,
            List<ToolDefinition> toolDefinitions) {
        Map<String, Object> body = new LinkedHashMap<>();
        String resolvedModel = (options.getModel() == null || options.getModel().isBlank())
                ? model
                : options.getModel();
        body.put("model", resolvedModel);
        body.put("input", toInputItems(prompt.getInstructions()));
        if (!toolDefinitions.isEmpty()) {
            body.put("tools", toToolItems(toolDefinitions));
        }
        // 게이트웨이 키 매핑 401 방지 및 외부 대화 미보관을 위해 항상 무상태(store=false)로 호출한다.
        body.put("store", false);
        body.put("text", Map.of("format", Map.of("type", "json_object")));
        try {
            return JSON.writeValueAsString(body);
        } catch (JsonProcessingException ex) {
            throw Judgment.invalid();
        }
    }

    private List<Map<String, Object>> toInputItems(List<Message> messages) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Message message : messages) {
            if (message instanceof SystemMessage systemMessage) {
                items.add(roleContent("developer", systemMessage.getText()));
            } else if (message instanceof UserMessage userMessage) {
                items.add(roleContent("user", userMessage.getText()));
            } else if (message instanceof AssistantMessage assistantMessage) {
                if (assistantMessage.hasToolCalls()) {
                    for (AssistantMessage.ToolCall call : assistantMessage.getToolCalls()) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("type", "function_call");
                        item.put("call_id", call.id());
                        item.put("name", call.name());
                        item.put("arguments", call.arguments() == null ? "{}" : call.arguments());
                        items.add(item);
                    }
                } else if (assistantMessage.getText() != null && !assistantMessage.getText().isBlank()) {
                    items.add(roleContent("assistant", assistantMessage.getText()));
                }
            } else if (message instanceof ToolResponseMessage toolResponseMessage) {
                for (ToolResponseMessage.ToolResponse toolResponse : toolResponseMessage.getResponses()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("type", "function_call_output");
                    item.put("call_id", toolResponse.id());
                    item.put("output", toolResponse.responseData() == null ? "" : toolResponse.responseData());
                    items.add(item);
                }
            }
        }
        return items;
    }

    private static Map<String, Object> roleContent(String role, String content) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("role", role);
        item.put("content", content == null ? "" : content);
        return item;
    }

    private List<Map<String, Object>> toToolItems(List<ToolDefinition> definitions) {
        List<Map<String, Object>> tools = new ArrayList<>(definitions.size());
        for (ToolDefinition definition : definitions) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "function");
            item.put("name", definition.name());
            item.put("description", definition.description() == null ? "" : definition.description());
            item.put("parameters", parseSchema(definition.inputSchema()));
            tools.add(item);
        }
        return tools;
    }

    private static JsonNode parseSchema(String inputSchema) {
        if (inputSchema == null || inputSchema.isBlank()) {
            return JSON.createObjectNode().put("type", "object");
        }
        try {
            return JSON.readTree(inputSchema);
        } catch (JsonProcessingException ex) {
            throw Judgment.invalid();
        }
    }

    private ChatResponse parseResponse(String responseBody) {
        JsonNode root;
        try {
            root = JSON.readTree(responseBody);
        } catch (JsonProcessingException ex) {
            throw Judgment.invalid();
        }
        if (root == null || !root.isObject()) {
            throw Judgment.invalid();
        }
        if (root.has("error") && !root.get("error").isNull()) {
            throw Judgment.invalid();
        }

        String status = root.path("status").asText("");
        JsonNode output = root.path("output");
        if (!output.isArray()) {
            throw Judgment.invalid();
        }

        List<AssistantMessage.ToolCall> toolCalls = new ArrayList<>();
        StringBuilder outputText = new StringBuilder();
        for (JsonNode item : output) {
            String type = item.path("type").asText("");
            if ("function_call".equals(type)) {
                String callId = item.path("call_id").asText("");
                if (callId.isBlank()) {
                    callId = item.path("id").asText("");
                }
                String name = item.path("name").asText("");
                String arguments = item.path("arguments").asText("");
                if (callId.isBlank() || name.isBlank()) {
                    throw Judgment.invalid();
                }
                toolCalls.add(new AssistantMessage.ToolCall(callId, "function", name, arguments));
            } else if ("message".equals(type)) {
                JsonNode contentArray = item.path("content");
                if (contentArray.isArray()) {
                    for (JsonNode part : contentArray) {
                        String partType = part.path("type").asText("");
                        if ("output_text".equals(partType)) {
                            outputText.append(part.path("text").asText(""));
                        } else if ("refusal".equals(partType)) {
                            throw Judgment.invalid();
                        }
                    }
                }
            }
        }

        if (!toolCalls.isEmpty()) {
            if (!"completed".equalsIgnoreCase(status)) {
                throw Judgment.invalid();
            }
            AssistantMessage message = new AssistantMessage("", Map.of(), List.copyOf(toolCalls));
            ChatGenerationMetadata metadata = ChatGenerationMetadata.builder()
                    .finishReason("TOOL_CALLS")
                    .build();
            return new ChatResponse(List.of(new Generation(message, metadata)));
        }

        String finishReason = resolveFinishReason(status, root.path("incomplete_details"));
        AssistantMessage message = new AssistantMessage(outputText.toString());
        ChatGenerationMetadata metadata = ChatGenerationMetadata.builder()
                .finishReason(finishReason)
                .build();
        return new ChatResponse(List.of(new Generation(message, metadata)));
    }

    private static String resolveFinishReason(String status, JsonNode incompleteDetails) {
        boolean hasIncomplete = incompleteDetails != null && !incompleteDetails.isMissingNode()
                && !incompleteDetails.isNull();
        if ("completed".equalsIgnoreCase(status) && !hasIncomplete) {
            return "STOP";
        }
        if ("incomplete".equalsIgnoreCase(status) || hasIncomplete) {
            return "LENGTH";
        }
        return status.isBlank() ? "UNKNOWN" : status.toUpperCase(Locale.ROOT);
    }
}
