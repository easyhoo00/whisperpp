package com.github.shekohex.whisperpp.bubble

import com.github.shekohex.whisperpp.data.ModelConfig
import com.github.shekohex.whisperpp.data.PromptComposer
import com.github.shekohex.whisperpp.data.ServiceProvider
import com.github.shekohex.whisperpp.dictation.EnhancementOutcome
import com.github.shekohex.whisperpp.dictation.EnhancementRunner
import com.github.shekohex.whisperpp.dictation.FailureReason
import com.github.shekohex.whisperpp.domain.providers.EnhancementProvider
import com.github.shekohex.whisperpp.domain.providers.EnhancementRequest

private const val TIMEOUT_MS = 20_000L

/** Translates a Korean message into English with the text model picked by [TranslationModel]. */
internal class BubbleTranslator(
    private val providers: suspend () -> List<ServiceProvider>,
    /** The provider and model id chosen for enhancement, if any. */
    private val textSelection: suspend () -> Pair<String, String>?,
    private val hasCredential: (providerId: String) -> Boolean,
    private val connect: (ServiceProvider, ModelConfig) -> Result<EnhancementProvider>,
    private val prompt: () -> String,
    private val runner: EnhancementRunner = EnhancementRunner(),
) {
    sealed interface Outcome {
        data class Translated(val text: String) : Outcome
        data object NoModel : Outcome
        data object TimedOut : Outcome

        /** [error] is null when the model answered with nothing usable. */
        data class Failed(val error: Throwable?) : Outcome
    }

    suspend fun translate(text: String): Outcome {
        val choice = TranslationModel.pick(providers(), textSelection(), hasCredential) ?: return Outcome.NoModel
        val model = connect(choice.provider, choice.model).getOrElse { return Outcome.Failed(it) }
        val outcome = runner.run(rawText = text, budgetMs = TIMEOUT_MS) { attemptTimeoutMs ->
            model.enhance(
                EnhancementRequest(
                    systemPrompt = prompt(),
                    userText = text,
                    thinking = choice.thinking,
                    timeoutMs = attemptTimeoutMs,
                )
            ).getOrThrow()
        }
        return when (outcome) {
            is EnhancementOutcome.Succeeded ->
                PromptComposer.cleanEnhancementOutput(outcome.enhancedText)?.let(Outcome::Translated) ?: Outcome.Failed(null)
            is EnhancementOutcome.Skipped -> Outcome.Failed(null)
            is EnhancementOutcome.Failed -> when (val reason = outcome.reason) {
                FailureReason.Timeout -> Outcome.TimedOut
                is FailureReason.Transient -> Outcome.Failed(reason.error)
                is FailureReason.NonTransient -> Outcome.Failed(reason.error)
            }
        }
    }
}
