package com.arthur.refineloop.pipeline.support;

import com.arthur.refineloop.capability.runtime.llm.ChatClientProvider;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 按系统提示词动态生成输出的 {@code ChatClientProvider}：并行 per-stock 阶段里
 * 「第 N 次调用对应哪只标的」不确定，静态队列桩会串答；这里从系统提示词中解析标的代码，
 * 由工厂函数即时生成该标的的合法输出（与 {@code StubChatClientProvider} 互补）。
 */
public class DynamicChatClientProvider implements ChatClientProvider {

    private final Function<String, String> outputFactory;
    private final AtomicInteger callCount = new AtomicInteger();
    /** 请求构建（system→user→options→call）与响应求值发生在同一线程；并行标的互不串扰。 */
    private final ThreadLocal<String> currentSystemPrompt = new ThreadLocal<>();
    private final ChatClient client;
    private final ChatOptions options = mock(ChatOptions.class);

    public DynamicChatClientProvider(Function<String, String> outputFactory) {
        this.outputFactory = outputFactory;
        this.client = buildClient();
    }

    public int callCount() {
        return callCount.get();
    }

    @Override
    public ChatClient clientFor(String profile) {
        return client;
    }

    @Override
    public ChatOptions optionsFor(String profile, Double temperature, Integer maxTokens) {
        return options;
    }

    private ChatClient buildClient() {
        ChatClient stub = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(stub.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenAnswer(invocation -> {
            currentSystemPrompt.set(invocation.getArgument(0));
            callCount.incrementAndGet();
            return requestSpec;
        });
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.options(any(ChatOptions.class))).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callSpec);
        when(callSpec.chatResponse()).thenAnswer(invocation ->
                response(outputFactory.apply(currentSystemPrompt.get())));
        return stub;
    }

    private static ChatResponse response(String text) {
        ChatResponse response = mock(ChatResponse.class);
        Generation generation = mock(Generation.class);
        org.springframework.ai.chat.messages.AssistantMessage message =
                mock(org.springframework.ai.chat.messages.AssistantMessage.class);
        ChatResponseMetadata metadata = mock(ChatResponseMetadata.class);
        org.springframework.ai.chat.metadata.Usage usage = mock(org.springframework.ai.chat.metadata.Usage.class);
        when(response.getResult()).thenReturn(generation);
        when(generation.getOutput()).thenReturn(message);
        when(message.getText()).thenReturn(text);
        when(response.getMetadata()).thenReturn(metadata);
        when(metadata.getModel()).thenReturn("stub-model");
        when(metadata.getUsage()).thenReturn(usage);
        when(usage.getPromptTokens()).thenReturn(320);
        when(usage.getCompletionTokens()).thenReturn(180);
        when(usage.getTotalTokens()).thenReturn(500);
        return response;
    }
}
