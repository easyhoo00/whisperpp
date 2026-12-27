package com.github.shekohex.whisperpp.bubble

import com.github.shekohex.whisperpp.data.ModelConfig
import com.github.shekohex.whisperpp.data.ProviderAuthMode
import com.github.shekohex.whisperpp.data.ServiceProvider
import com.github.shekohex.whisperpp.domain.providers.ThinkingConfig
import java.net.URI

/** The text model a translation goes to. */
internal data class TranslationModel(
    val provider: ServiceProvider,
    val model: ModelConfig,
    val thinking: ThinkingConfig,
) {
    companion object {
        const val OPENAI_MODEL = "gpt-6-luna"
        private const val OPENAI_HOST = "api.openai.com"

        /**
         * The model chosen for enhancement when it can be used; otherwise any OpenAI provider with a key, even
         * one set up only for speech, so translation needs no setup of its own.
         */
        fun pick(
            providers: List<ServiceProvider>,
            textSelection: Pair<String, String>?,
            hasCredential: (providerId: String) -> Boolean,
        ): TranslationModel? {
            val chosen = providers.find { it.id == textSelection?.first && (it.authMode == ProviderAuthMode.NO_AUTH || hasCredential(it.id)) }
            val chosenModel = chosen?.models?.find { it.id == textSelection?.second && it.capabilities.text }
            if (chosen != null && chosenModel != null) {
                return TranslationModel(chosen, chosenModel, ThinkingConfig.from(chosen, chosenModel))
            }
            val openAi = providers.find { it.isOpenAi() && hasCredential(it.id) } ?: return null
            // Low effort: as good as the default for short messages in our comparison, and faster.
            return TranslationModel(openAi, ModelConfig(OPENAI_MODEL, OPENAI_MODEL), ThinkingConfig.Enabled("low"))
        }

        private fun ServiceProvider.isOpenAi(): Boolean =
            runCatching { URI(endpoint.trim()).host }.getOrNull().equals(OPENAI_HOST, ignoreCase = true)
    }
}
