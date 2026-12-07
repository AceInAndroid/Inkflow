package com.anxcye.anx_reader.device_desktop

import java.util.UUID
import kotlin.random.Random

internal data class StandbyImage(val path: String, val title: String, val hash: String)

internal data class RotationState(
    val images: List<StandbyImage> = emptyList(),
    val remaining: List<String> = emptyList(),
    val current: StandbyImage? = null,
    val before: StandbyImage? = null,
    val baseline: String? = null,
    val enabled: Boolean = false,
    val error: String? = null,
    val pending: Boolean = false,
)

/** Accessed only on the desktop worker. No I/O occurs until the caller requests it. */
internal class StandbyRotation(
    private val read: () -> RotationState,
    private val save: (RotationState) -> Unit,
    private val usable: (StandbyImage) -> Boolean,
    private val stage: (StandbyImage) -> Boolean,
    private val apply: (String?, Boolean) -> Unit,
    private val restore: (String?) -> Unit,
    private val random: Random = Random.Default,
) {
    fun status(): RotationState = read().let {
        if (it.pending) it.copy(current = null,
            error = it.error ?: "上次写入中断，当前壁纸未核实。请手动重试或恢复。") else it
    }

    fun add(images: List<StandbyImage>): RotationState {
        val state = read()
        val existing = state.images.associateBy { it.hash }
        val added = images.distinctBy { it.hash }.filter { existing[it.hash]?.let(usable) != true }
        return state.copy(images = (added + state.images).distinctBy { it.hash }).also(save)
    }

    fun remove(hash: String): RotationState = read().let { state ->
        val images = state.images.filterNot { it.hash == hash }
        state.copy(images = images, remaining = state.remaining - hash,
            error = if (state.enabled && images.size < 2) TOO_FEW else state.error).also(save)
    }

    fun stop(): RotationState = read().let {
        it.copy(enabled = false, remaining = emptyList(), error = it.error.takeIf { _ -> it.pending }).also(save)
    }

    fun start(): RotationState {
        val state = read()
        check(!state.enabled && !state.pending) { "请先停止或恢复当前轮换" }
        return next(state.copy(enabled = true, remaining = emptyList(), error = null,
            before = state.current, baseline = UUID.randomUUID().toString()),
            capture = true, allowed = { true })
    }

    fun next(automatic: Boolean, allowed: () -> Boolean = { true }): RotationState {
        val state = read()
        if (!state.enabled || (automatic && (state.error != null || state.pending))) return status()
        return next(state, capture = false, allowed = allowed, automatic = automatic)
    }

    private fun next(
        state: RotationState, capture: Boolean, allowed: () -> Boolean, automatic: Boolean = false,
    ): RotationState {
        val images = state.images.filter(usable).associateBy { it.hash }.toMutableMap()
        fun shuffle(): List<String> {
            val round = images.keys.shuffled(random)
            return if (round.size > 1 && round.first() == state.current?.hash) {
                round.drop(1) + round.first()
            } else round
        }
        var remaining = state.remaining.filter(images::containsKey).ifEmpty(::shuffle)
        while (images.size >= 2 && remaining.isNotEmpty()) {
            if (!allowed()) return status()
            val candidate = images.getValue(remaining.first())
            val staged = try { stage(candidate) } catch (failure: Exception) {
                val previous = if (capture) read() else state
                save(previous.copy(error = failure.message ?: "无法准备待机壁纸"))
                throw failure
            }
            if (!staged) {
                images.remove(candidate.hash)
                remaining = remaining.drop(1).ifEmpty(::shuffle)
                continue
            }
            if (!allowed()) return status()
            val prepared = state.copy(images = images.values.toList(), remaining = remaining)
            return transaction(prepared, onFailure = {
                if (capture) state.copy(images = prepared.images, remaining = emptyList(), enabled = false, error = it)
                else prepared.copy(error = it)
            }, write = { apply(if (capture) prepared.baseline else null, automatic) }) {
                prepared.copy(current = candidate, remaining = remaining.drop(1), error = null, pending = false)
            }
        }
        val previous = if (capture) read() else state
        return previous.copy(images = images.values.toList(), remaining = emptyList(), error = TOO_FEW).also(save)
    }

    fun setFixed(image: StandbyImage) {
        val state = read()
        transaction(state, write = { apply(null, false) }) {
            state.copy(current = image, before = null, baseline = null, enabled = false,
                remaining = emptyList(), pending = false, error = null)
        }
    }

    fun restore(beforeRotation: Boolean): RotationState {
        val state = read()
        val token = if (beforeRotation) checkNotNull(state.baseline) { "没有本次轮换的备份" } else null
        val stopped = state.copy(enabled = false, remaining = emptyList())
        return transaction(stopped, write = { restore(token) }) {
            stopped.copy(current = if (beforeRotation) state.before else null,
                before = null, baseline = null, pending = false, error = null)
        }
    }

    private fun transaction(
        state: RotationState,
        onFailure: (String) -> RotationState = { state.copy(error = it) },
        write: () -> Unit,
        success: () -> RotationState,
    ): RotationState {
        save(state.copy(pending = true))
        try {
            write()
        } catch (failure: Exception) {
            val message = failure.message ?: "待机壁纸写入失败"
            val uncertain = failure is StandbyStateUnknown
            save(onFailure(message).copy(pending = state.pending || uncertain))
            throw failure
        }
        // If saving fails after the system write, leave the durable pending marker.
        return success().also(save)
    }

    companion object {
        private const val TOO_FEW = "至少需要两张有效壁纸，已保留上一张。"
    }
}

internal class StandbyStateUnknown(message: String) : IllegalStateException(message)

internal class StandbyWakeGate(initiallyInteractive: Boolean) {
    @Volatile private var generation = 0L
    private var armed = !initiallyInteractive

    fun screenOff() { armed = true; generation++ }

    fun screenOn(): Long? {
        if (!armed) return null
        armed = false
        return ++generation
    }

    fun isCurrent(ticket: Long) = generation == ticket
}
