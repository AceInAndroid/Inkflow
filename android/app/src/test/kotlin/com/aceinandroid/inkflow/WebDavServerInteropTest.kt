package com.aceinandroid.inkflow

import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebDavServerInteropTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun apacheAuthenticatedCollectionConditionalUpdateAndDownload() {
        val root = System.getenv("INKFLOW_TEST_DAV_DIR")
        assumeTrue("Requires a disposable local HTTPS WebDAV server", root != null)
        val directory = File(requireNotNull(root))
        val port = File(directory, "port").readText().trim().toInt()
        val password = File(directory, "pw").readText().trim()
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            File(directory, "cert").inputStream().use {
                setCertificateEntry("fixture", CertificateFactory.getInstance("X.509").generateCertificate(it))
            }
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(trustStore)
        }.trustManagers.filterIsInstance<X509TrustManager>().single()
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val client = OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust).followRedirects(false).build()
        val endpoint = "https://127.0.0.1:$port"
        val transport = WebDavTransport(endpoint, "reader", password, client)
        val folder = "run-${UUID.randomUUID()}/资料"
        val filename = "reader skills.json"
        val path = "$folder/$filename"
        val unauthorized = WebDavTransport(endpoint, "reader", "invalid", client)
        assertTrue(assertThrows(IOException::class.java) { unauthorized.resources(folder) }.message!!.contains("401"))
        transport.ensureDirectory(folder)
        val source = temporary.newFile().apply { writeText("initial") }
        transport.upload(path, source, WebDavWriteCondition.Absent)
        fun resource() = transport.resources(folder).single { it.name == filename }
        // mod_dav initially publishes a weak validator when a file is less than a second old.
        var etag = requireNotNull(resource().etag)
        if (etag.startsWith("W/")) {
            assertTrue(assertThrows(IOException::class.java) {
                transport.upload(path, source, WebDavWriteCondition.Match(etag))
            }.message!!.contains("412"))
            val deadline = System.nanoTime() + 5_000_000_000L
            while (etag.startsWith("W/") && System.nanoTime() < deadline) {
                Thread.sleep(150)
                etag = requireNotNull(resource().etag)
            }
        }
        assertFalse("Strong validator for the existing revision", etag.startsWith("W/"))
        source.writeText("new content for the next revision")
        transport.upload(path, source, WebDavWriteCondition.Match(etag))
        assertTrue(assertThrows(IOException::class.java) {
            transport.upload(path, source, WebDavWriteCondition.Match(etag))
        }.message!!.contains("412"))
        val destination = File(temporary.root, "download")
        transport.download(path, destination)
        assertArrayEquals(source.readBytes(), destination.readBytes())
        assertEquals(source.length(), resource().size)
    }
}
