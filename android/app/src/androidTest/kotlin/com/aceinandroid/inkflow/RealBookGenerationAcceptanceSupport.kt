package com.aceinandroid.inkflow

import com.aceinandroid.inkflow.core.ai.AiTransportFailure
import kotlinx.coroutines.TimeoutCancellationException
import java.io.File
import java.io.FileOutputStream
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Test-only policy. Never stringify an exception, config, payload, or source into a diagnostic. */
internal object RealBookGenerationAcceptanceSupport {
    fun runId(value: String?): String = value?.also {
        require(UUID.fromString(it).toString() == it)
    } ?: UUID.randomUUID().toString()

    fun flag(value: String?, default: Boolean = false): Boolean = when (value) {
        null -> default
        "true" -> true
        "false" -> false
        else -> throw IllegalArgumentException()
    }

    fun selection(value: String?): String = value?.split(',')?.map {
        requireNotNull(it.trim().toIntOrNull()).also { index -> require(index >= 0) }
    }?.also { require(it.isNotEmpty() && it.distinct().size == it.size) }?.joinToString(",") ?: "default"

    fun digest(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    fun sourceHash(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                hash.update(buffer, 0, size)
            }
        }
        return hex(hash.digest())
    }

    // Bind the exact private configuration bytes without copying addresses/credentials into manifest.
    fun settingsBinding(bytes: ByteArray, salt: ByteArray): String {
        require(salt.size == 32)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        return hex(mac.doFinal(bytes))
    }

    data class FrozenInputs(val protocol: String, val scope: String, val scopeAuthorized: Boolean,
                            val selection: String, val sourceHash: String, val settingsBinding: String) {
        fun requireSame(other: FrozenInputs) { require(this == other) }
    }

    data class Checkpoint(val id: String, val hash: String, val chapter: String,
                          val start: Int, val end: Int, val pipeline: String)

    /** Production commits a source-ordered prefix. Reject duplicates, edits, gaps or unknown chunks. */
    fun remaining(expected: List<Checkpoint>, committed: List<Checkpoint>): List<Checkpoint> {
        require(expected.isNotEmpty() && expected.map { it.id }.distinct().size == expected.size)
        require(committed.size <= expected.size && expected.take(committed.size) == committed)
        return expected.drop(committed.size)
    }

    data class Failure(val category: String, val causeCategory: String,
                       val retryable: Boolean, val httpStatus: String)

    fun failure(error: Throwable): Failure {
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        val chain = ArrayList<Throwable>()
        var current: Throwable? = error
        while (current != null && chain.size < 12 && seen.add(current)) {
            chain += current
            current = current.cause
        }
        val transport = chain.filterIsInstance<AiTransportFailure>().firstOrNull()
        // Prefer structured transport metadata; strict legacy fixed-message compatibility only.
        // Arbitrary messages (including JSON bodies) never leave this function.
        val status = transport?.httpStatus?.takeIf { it in 100..599 }?.toString()
            ?: transport?.message?.let { Regex("^AI HTTP ([1-5][0-9]{2})$").matchEntire(it)?.groupValues?.get(1) }
        return Failure(category(error), chain.getOrNull(1)?.let(::category) ?: "none",
            transport?.retryable ?: chain.any { it is SocketException || it is SocketTimeoutException || it is UnknownHostException || it is TimeoutCancellationException }, status ?: "NOT_EXPOSED")
    }

    private fun category(error: Throwable): String = error.javaClass.simpleName
        .takeIf { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,79}")) } ?: "Throwable"

    /** Same-directory atomic replacement, synced before service.run can commit a checkpoint. */
    fun writePrivate(file: File, text: String) {
        val temp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temp).use { stream ->
            stream.write(text.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        check(temp.renameTo(file))
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
}
