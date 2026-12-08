package com.learningpath.agent

import com.learningpath.model.LlmTestMode
import java.util.concurrent.atomic.AtomicInteger

/**
 * Simulates an environment with no LLM configured (pure offline deterministic mode).
 */
class NoLlmProvider : LlmProvider {
    override val providerName: String = "none"
    override val modelName: String = "disabled"
    override fun isConfigured(): Boolean = false
    override suspend fun completeJson(systemPrompt: String, userPrompt: String): String {
        error("LLM disabled (No LLM test provider)")
    }
}

/**
 * Simulates an unreliable / broken LLM that alternates between returning
 * malformed garbage characters and failing with a timeout / no-response error.
 */
class BrokenLlmProvider : LlmProvider {
    private val callCounter = AtomicInteger(0)

    override val providerName: String = "broken-simulator"
    override val modelName: String = "broken-v0"
    override fun isConfigured(): Boolean = true

    override suspend fun completeJson(systemPrompt: String, userPrompt: String): String {
        val attempt = callCounter.getAndIncrement()
        if (attempt % 2 == 0) {
            return "###@@@!!! GARBAGE_NON_JSON_RESPONSE_⚡_999 {{{[[[ §§§"
        }
        error("Simulated Broken LLM: no response / timeout")
    }
}

/**
 * Decorator over any [LlmProvider] that allows runtime switching between
 * the real provider (OK), [BrokenLlmProvider], and [NoLlmProvider] for QA/demo testing,
 * keeping [DeepSeekAgentService] completely unaware of test simulation.
 */
class SwitchableLlmProvider(
    private val liveProvider: LlmProvider,
    private val brokenProvider: LlmProvider = BrokenLlmProvider(),
    private val noLlmProvider: LlmProvider = NoLlmProvider()
) : LlmProvider {

    @Volatile
    var mode: LlmTestMode = LlmTestMode.OK
        private set

    private fun activeProvider(): LlmProvider = when (mode) {
        LlmTestMode.OK -> liveProvider
        LlmTestMode.BROKEN -> brokenProvider
        LlmTestMode.NO_LLM -> noLlmProvider
    }

    fun switchMode(newMode: LlmTestMode) {
        mode = newMode
    }

    override val providerName: String
        get() = activeProvider().providerName

    override val modelName: String
        get() = activeProvider().modelName

    override fun isConfigured(): Boolean = activeProvider().isConfigured()

    override suspend fun completeJson(systemPrompt: String, userPrompt: String): String =
        activeProvider().completeJson(systemPrompt, userPrompt)
}
