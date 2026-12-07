package com.anxcye.anx_reader.device_desktop

import kotlin.random.Random

fun main() {
    val a = StandbyImage("/a", "A", "a")
    val b = StandbyImage("/b", "B", "b")
    val c = StandbyImage("/c", "C", "c")
    val missing = mutableSetOf<String>()
    val invalid = mutableSetOf<String>()
    var state = RotationState(current = a)
    var staged: StandbyImage? = null
    var writes = 0
    var deny = false
    var savedToken: String? = null
    fun rotation() = StandbyRotation({ state }, { state = it },
        { it.hash !in missing }, { staged = it; it.hash !in invalid },
        { token, _ ->
            check(state.pending)
            if (deny) error("Root permission denied")
            if (token != null) savedToken = token
            writes++
        }, { token -> check(token == savedToken); writes++ }, Random(31))
    check(rotation().add(listOf(a, a.copy(path = "/duplicate"))).images == listOf(a))
    check(!rotation().start().enabled && writes == 0)
    rotation().add(listOf(b, c))
    val first = rotation().start().current!!
    check(first != a && state.before == a && savedToken != null)
    val second = rotation().next(true).current!!
    val third = rotation().next(true).current!!
    check(setOf(first, second, third) == setOf(a, b, c))
    check(rotation().next(true).current != third)
    val current = state.current
    val pending = state.remaining
    deny = true
    check(runCatching { rotation().next(true) }.isFailure)
    val failed = staged
    check(state.remaining == pending && state.current == current && state.error != null)
    deny = false
    rotation().next(true)
    check(state.current == current)
    rotation().next(false)
    check(state.current == failed && state.error == null)
    val beforeStop = state.current
    val beforeWrites = writes
    rotation().next(true) { false }
    check(writes == beforeWrites)
    rotation().stop()
    rotation().next(true)
    check(writes == beforeWrites && state.current == beforeStop && state.baseline != null)
    rotation().restore(true)
    check(state.current == a && state.baseline == null && !state.enabled)
    rotation().start()
    state = state.copy(pending = true)
    check(rotation().status().current == null)
    rotation().next(true)
    check(state.pending)
    missing.add("b")
    invalid.add("c")
    state = state.copy(remaining = listOf("c"), pending = false)
    val beforeInvalid = writes
    rotation().next(false)
    check(writes == beforeInvalid && state.images == listOf(a) && state.error != null)
    rotation().setFixed(b)
    check(!state.enabled && state.current == b && state.baseline == null)

    val gate = StandbyWakeGate(true)
    check(gate.screenOn() == null)
    gate.screenOff()
    val ticket = gate.screenOn()!!
    check(gate.isCurrent(ticket) && gate.screenOn() == null)
    gate.screenOff()
    check(!gate.isCurrent(ticket) && gate.screenOn() != null)
    check(StandbyWakeGate(false).screenOn() != null)
}
