package com.brightbulk.app.campaign

import android.util.Log
import com.brightbulk.app.domain.CampaignConfig
import com.brightbulk.app.domain.Contact
import com.brightbulk.app.domain.MessageTemplate
import com.brightbulk.app.domain.RateLimiter
import com.brightbulk.app.domain.RecipientResult
import com.brightbulk.app.domain.RecipientState
import com.brightbulk.app.network.ApiResult
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sends one campaign sequentially on a background thread with:
 *  - a configurable pause between sends (rate limiting),
 *  - retries with backoff for transient failures / HTTP 429 only,
 *  - pause / resume / stop,
 *  - a [RecipientResult] per contact, reported live via [Listener].
 *
 * The [sender] performs the actual official-API call for one contact and
 * receives the already-personalized message text.
 */
class CampaignEngine(
    private val config: CampaignConfig,
    private val sender: (Contact, String) -> ApiResult,
    private val listener: Listener
) {
    interface Listener {
        fun onProgress(done: Int, total: Int, sent: Int, failed: Int)
        fun onRecipient(result: RecipientResult)
        fun onFinished(results: List<RecipientResult>, stopped: Boolean)
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bright-bulk-campaign").apply { isDaemon = true }
    }
    private val running = AtomicBoolean(false)
    @Volatile private var paused = false
    @Volatile private var stopped = false

    val isRunning: Boolean get() = running.get()
    val isPaused: Boolean get() = paused

    fun start(contacts: List<Contact>) {
        if (!running.compareAndSet(false, true)) return
        paused = false
        stopped = false
        executor.execute { run(contacts) }
    }

    fun pause() { paused = true }
    fun resume() { paused = false }
    fun stop() { stopped = true; paused = false }
    fun shutdown() { stop(); executor.shutdownNow() }

    private fun run(contacts: List<Contact>) {
        val results = mutableListOf<RecipientResult>()
        var sent = 0
        var failed = 0
        try {
            contacts.forEachIndexed { index, contact ->
                if (stopped) return@forEachIndexed
                awaitWhilePaused()
                if (stopped) return@forEachIndexed

                val result = sendWithRetries(contact)
                results.add(result)
                if (result.state == RecipientState.SENT) sent++ else failed++
                listener.onRecipient(result)
                listener.onProgress(index + 1, contacts.size, sent, failed)

                if (index < contacts.lastIndex && !stopped) {
                    sleepInterruptibly(config.delayMs)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Campaign crashed", e)
        } finally {
            running.set(false)
            listener.onFinished(results.toList(), stopped)
        }
    }

    private fun sendWithRetries(contact: Contact): RecipientResult {
        val text = MessageTemplate.render(config.messageTemplate, contact)
        var attempt = 0
        while (true) {
            attempt++
            val outcome = runCatching { sender(contact, text) }
                .getOrElse { ApiResult.Failure("خطأ غير متوقع: ${it.message}", transient = true) }
            when (outcome) {
                is ApiResult.Success -> return RecipientResult(
                    contact, RecipientState.SENT,
                    outcome.detail.ifBlank { "تم الإرسال" }, attempt
                )
                is ApiResult.Failure -> {
                    val mayRetry = outcome.transient && attempt <= config.maxRetries && !stopped
                    if (!mayRetry) {
                        return RecipientResult(
                            contact, RecipientState.FAILED, outcome.message, attempt
                        )
                    }
                    Log.w(TAG, "Retry $attempt for ${contact.id}: ${outcome.message}")
                    sleepInterruptibly(RateLimiter.retryDelayMs(attempt, outcome.retryAfterSeconds))
                    awaitWhilePaused()
                }
            }
        }
    }

    private fun awaitWhilePaused() {
        while (paused && !stopped) sleepInterruptibly(250)
    }

    private fun sleepInterruptibly(ms: Long) {
        var remaining = ms
        while (remaining > 0 && !stopped) {
            val chunk = minOf(remaining, 250L)
            try {
                Thread.sleep(chunk)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
            remaining -= chunk
        }
    }

    private companion object { const val TAG = "CampaignEngine" }
}
