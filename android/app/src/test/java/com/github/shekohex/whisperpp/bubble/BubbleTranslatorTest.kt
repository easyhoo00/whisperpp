package com.github.shekohex.whisperpp.bubble

import com.github.shekohex.whisperpp.core.network.NetworkError
import com.github.shekohex.whisperpp.data.ModelCapabilities
import com.github.shekohex.whisperpp.data.ModelConfig
import com.github.shekohex.whisperpp.data.ProviderType
import com.github.shekohex.whisperpp.data.ServiceProvider
import com.github.shekohex.whisperpp.domain.providers.EnhancementProvider
import com.github.shekohex.whisperpp.domain.providers.EnhancementRequest
import com.github.shekohex.whisperpp.domain.providers.ThinkingConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleTranslatorTest {
    private val soniox = provider("soniox", ProviderType.SONIOX, "https://stt-rt.soniox.com", ModelConfig("stt-rt-v6", "v6", ModelCapabilities.stt(ProviderType.SONIOX)))
    private val openAiSpeech = provider("openai", ProviderType.OPENAI, "https://api.openai.com/v1", ModelConfig("whisper-1", "Whisper", ModelCapabilities.stt(ProviderType.OPENAI)))
    private val custom = provider("custom", ProviderType.CUSTOM, "https://api.groq.com/openai/v1", ModelConfig("some-model", "Some model"))

    @Test
    fun pick_usesAnOpenAiKeySetUpOnlyForSpeech() {
        val picked = TranslationModel.pick(listOf(soniox, custom, openAiSpeech), textSelection = null) { true }

        assertEquals("openai", picked?.provider?.id)
        assertEquals(TranslationModel.OPENAI_MODEL, picked?.model?.id)
        assertEquals(ThinkingConfig.Enabled("low"), picked?.thinking)
    }

    @Test
    fun pick_prefersTheChosenTextModel_whenItCanBeUsed() {
        val providers = listOf(openAiSpeech, custom)

        assertEquals("custom", TranslationModel.pick(providers, "custom" to "some-model") { true }?.provider?.id)
        assertEquals("openai", TranslationModel.pick(providers, "custom" to "removed") { true }?.provider?.id)
        assertEquals("openai", TranslationModel.pick(providers, "custom" to "some-model") { it == "openai" }?.provider?.id)
        assertEquals(TranslationModel.OPENAI_MODEL, TranslationModel.pick(providers, "openai" to "whisper-1") { true }?.model?.id)
    }

    @Test
    fun pick_returnsNothing_withoutAnOpenAiKey() {
        assertNull(TranslationModel.pick(listOf(soniox, custom), null) { true })
        assertNull(TranslationModel.pick(listOf(openAiSpeech), null) { false })
    }

    @Test
    fun translate_sendsTheTextAndReturnsCleanEnglish() = runBlocking {
        val requests = mutableListOf<EnhancementRequest>()
        val result = translator { requests += it; Result.success("<TRANSCRIPT>Hello.</TRANSCRIPT>") }.translate("안녕하세요")

        assertEquals(BubbleTranslator.Outcome.Translated("Hello."), result)
        assertEquals("안녕하세요", requests.single().userText)
        assertEquals("PROMPT", requests.single().systemPrompt)
    }

    @Test
    fun translate_reportsProviderErrors() = runBlocking {
        val error = NetworkError.InvalidResponse("bad")
        val result = translator { Result.failure(error) }.translate("안녕하세요")

        assertTrue(result is BubbleTranslator.Outcome.Failed)
        assertEquals(error, (result as BubbleTranslator.Outcome.Failed).error)
    }

    private fun translator(answer: (EnhancementRequest) -> Result<String>) = BubbleTranslator(
        providers = { listOf(openAiSpeech) },
        textSelection = { null },
        hasCredential = { true },
        connect = { _, _ ->
            Result.success(object : EnhancementProvider {
                override val id = "fake"
                override suspend fun enhance(req: EnhancementRequest) = answer(req)
                override suspend fun verify() = Result.success(Unit)
            })
        },
        prompt = { "PROMPT" },
    )

    private fun provider(id: String, type: ProviderType, endpoint: String, model: ModelConfig) =
        ServiceProvider(id = id, name = id, type = type, endpoint = endpoint, models = listOf(model))
}
