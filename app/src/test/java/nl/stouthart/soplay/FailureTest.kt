package nl.stouthart.soplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.concurrent.thread

class FailureTest {
    init {
        hereAllowed = true // This class's own servers run here
    }

    private val deck = "https://192.168.8.2:8788/file?u=x&s=y"

    private fun kind(error: Throwable, url: String = deck) = failureOf(error, url).kind

    @Test
    fun aCertificateForAnotherNameSaysSo() {
        // As Android words it where the address isn't in the certificate, and as a handshake may.
        assertEquals(Failure(Failure.Kind.CERTIFICATE_NAME, "192.168.8.2"), failureOf(SSLPeerUnverifiedException("Hostname 192.168.8.2 not verified"), deck))
        val handshake = SSLHandshakeException("Chain validation failed")
        handshake.initCause(CertificateException("No subject alternative names matching IP address 192.168.8.2 found"))
        assertEquals(Failure.Kind.CERTIFICATE_NAME, kind(handshake))
    }

    @Test
    fun aCertificateThatIsOffSaysHow() {
        fun handshake(cause: Throwable) = SSLHandshakeException("Chain validation failed").also { it.initCause(cause) }
        assertEquals(Failure.Kind.CERTIFICATE_TRUST, kind(handshake(CertPathValidatorException("Trust anchor for certification path not found."))))
        assertEquals(Failure.Kind.CERTIFICATE_TRUST, kind(handshake(CertificateException("Unknown issuer"))))
        assertEquals(Failure.Kind.CERTIFICATE_EXPIRED, kind(handshake(CertificateExpiredException())))
        assertEquals(Failure.Kind.CERTIFICATE_NOT_YET_VALID, kind(handshake(CertificateNotYetValidException())))
    }

    @Test
    fun certificateWrappersDoNotHideTheSpecificReason() {
        val expired = CertPathValidatorException("timestamp check failed", CertificateExpiredException())
        val future = CertPathValidatorException("timestamp check failed", CertificateNotYetValidException())
        for ((cause, expected) in listOf(expired to Failure.Kind.CERTIFICATE_EXPIRED, future to Failure.Kind.CERTIFICATE_NOT_YET_VALID)) {
            val handshake = SSLHandshakeException("Chain validation failed")
            handshake.initCause(CertificateException("Chain validation failed", cause))
            assertEquals(expected, kind(handshake))
        }
        // A validator can give the reason without wrapping a more specific exception.
        for ((reason, expected) in listOf(
            CertPathValidatorException.BasicReason.EXPIRED to Failure.Kind.CERTIFICATE_EXPIRED,
            CertPathValidatorException.BasicReason.NOT_YET_VALID to Failure.Kind.CERTIFICATE_NOT_YET_VALID,
        )) {
            assertEquals(expected, kind(CertPathValidatorException("timestamp check failed", null, null, -1, reason)))
        }
    }

    @Test
    fun aSecureConnectionThatFailedOtherwiseIsOnlyThat() {
        assertEquals(Failure(Failure.Kind.NOT_SECURE, "192.168.8.2"), failureOf(SSLException("Connection closed by peer"), deck))
    }

    @Test
    fun theNetworkTellsWhatItDid() {
        val url = "http://nas.local:8200/track.flac"
        assertEquals(Failure(Failure.Kind.HOST_UNKNOWN, "nas.local"), failureOf(UnknownHostException("nas.local"), url))
        assertEquals(Failure.Kind.HOST_UNREACHABLE, kind(ConnectException("Connection refused"), url))
        assertEquals(Failure.Kind.HOST_UNREACHABLE, kind(NoRouteToHostException(), url))
        assertEquals(Failure.Kind.HOST_SILENT, kind(SocketTimeoutException("failed to connect"), url))
    }

    @Test
    fun aServerThatAnsweredWithAnErrorNamesIt() {
        assertEquals(Failure(Failure.Kind.HOST_STATUS, "192.168.8.2", 404), failureOf(HttpStatus(404, 0), deck))
        assertEquals(Failure(Failure.Kind.HOST_STATUS, "192.168.8.2", 301), failureOf(HttpStatus(301, 0), deck))
    }

    @Test
    fun theErrorThatTellsIsFoundUnderOthers() {
        assertEquals(Failure.Kind.HOST_UNREACHABLE, kind(IOException("read", IOException("fetch", ConnectException()))))
        // The first that tells wins: a connection that timed out is not what a wrapper's own class says.
        assertEquals(Failure.Kind.HOST_SILENT, kind(SSLException("wrapped", SocketTimeoutException())))
    }

    @Test
    fun aFileSaysWhatIsWrongWithIt() {
        assertEquals(Failure(Failure.Kind.FILE_MISSING), failureOf(FileNotFoundException("content://media/external/audio/media/7"), "content://media/external/audio/media/7"))
        assertEquals(Failure(Failure.Kind.FILE_UNREADABLE), failureOf(SecurityException("Permission Denial: reading"), "content://media/external/audio/media/7"))
        assertEquals(Failure.Kind.UNKNOWN, kind(SecurityException("permission")))
    }

    @Test
    fun whatTheErrorDoesNotSayStaysAsBefore() {
        assertEquals(Failure(Failure.Kind.UNKNOWN), failureOf(IllegalStateException("Stub"), deck))
        assertEquals(Failure(Failure.Kind.UNKNOWN), failureOf(IOException("Incomplete stream"), deck))
        // A reason that names a server needs one.
        assertEquals(Failure(Failure.Kind.UNKNOWN), failureOf(ConnectException(), "not an address"))
        assertEquals(Failure(Failure.Kind.UNKNOWN), failureOf(SSLException("x"), "content://media/external/audio/media/7"))
    }

    @Test
    fun aLoopOfCausesEnds() {
        val a = IOException("a")
        val b = IOException("b", a)
        a.initCause(b)
        assertEquals(Failure.Kind.UNKNOWN, kind(a))
    }

    // From the source to the words: a server that answers 404 gives the status, not "Couldn't play that".
    @Test(timeout = 5_000)
    fun aServerThatDoesNotHaveTheFileIsNamedWithItsStatus() {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                while (true) {
                    val client = try {
                        server.accept()
                    } catch (e: IOException) {
                        break
                    }
                    try {
                        client.use {
                            val asked = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                            while (asked.readLine().isNotEmpty()) {}
                            it.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                    } catch (e: IOException) { // A fetch that was left for another
                    }
                }
            }
            val url = "http://127.0.0.1:${server.localPort}/track.flac"
            val source = HttpSource(url, 64)
            try {
                val error = try {
                    source.getLength()
                    source.read(ByteArray(16), 0, 16)
                    null
                } catch (e: IOException) {
                    e
                }
                assertTrue(error?.cause is HttpStatus)
                assertEquals(Failure(Failure.Kind.HOST_STATUS, "127.0.0.1", 404), failureOf(error!!, url))
            } finally {
                source.close()
            }
        }
    }

    @Test(timeout = 5_000)
    fun aRedirectedStatusNamesTheServerThatAnswered() {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val client = try {
                        server.accept()
                    } catch (_: IOException) {
                        break
                    }
                    client.use {
                        val input = it.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                        val request = input.readLine().orEmpty()
                        while (!input.readLine().isNullOrEmpty()) {}
                        val response = if (request.contains("/start")) {
                            "HTTP/1.1 302 Found\r\nLocation: http://localhost:${server.localPort}/missing\r\n" +
                                "Content-Length: 0\r\nConnection: close\r\n\r\n"
                        } else {
                            "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        }
                        it.getOutputStream().write(response.toByteArray(Charsets.ISO_8859_1))
                    }
                }
            }
            val start = "http://127.0.0.1:${server.localPort}/start"
            val source = HttpSource(start, 64)
            try {
                val error = try {
                    source.read(ByteArray(16), 0, 16)
                    null
                } catch (e: IOException) {
                    e
                }
                assertEquals(Failure(Failure.Kind.HOST_STATUS, "localhost", 404), failureOf(requireNotNull(error), start))
            } finally {
                source.close()
            }
        }
    }
}
