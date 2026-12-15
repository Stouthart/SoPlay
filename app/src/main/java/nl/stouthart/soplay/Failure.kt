package nl.stouthart.soplay

import android.content.Context
import android.media.MediaParser
import java.io.FileNotFoundException
import java.net.ConnectException
import java.net.MalformedURLException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Why a track couldn't be played, as far as the error told: what Now Playing says in place of "Couldn't play that".
 * [host] is the server the track is on, and [code] what it answered with, where that is the reason.
 */
data class Failure(val kind: Kind, val host: String = "", val code: Int = 0) {
    /** What went wrong; [named] when the screen names the server. */
    enum class Kind(val named: Boolean) {
        UNKNOWN(false),
        AUDIO_BUSY(false),
        CERTIFICATE_NAME(true),
        CERTIFICATE_EXPIRED(true),
        CERTIFICATE_NOT_YET_VALID(true),
        CERTIFICATE_TRUST(true),
        NOT_SECURE(true),
        HOST_UNKNOWN(true),
        HOST_UNREACHABLE(true),
        HOST_SILENT(true),
        HOST_STATUS(true),
        FILE_MISSING(false),
        FILE_UNREADABLE(false),
    }
}

/** How many wrapped errors are looked into: a reader may wrap what the network threw, and a cause may lead back. */
private const val CAUSES = 8

/**
 * The reason [error] gives for [url] not playing. A reader may have wrapped the error that tells, so it looks into the
 * causes, looking past generic certificate wrappers for a specific reason; a secure connection that failed in a way
 * not told is that, and the rest is [Failure.Kind.UNKNOWN], which the screen words as `Couldn't play that`.
 */
internal fun failureOf(error: Throwable, url: String): Failure {
    var host = try {
        URL(url).host.orEmpty()
    } catch (e: MalformedURLException) {
        ""
    }
    var secure = false
    var certificate = false
    var e: Throwable? = error
    var left = CAUSES
    while (e != null && left-- > 0) {
        val kind = when (e) {
            is SSLPeerUnverifiedException -> Failure.Kind.CERTIFICATE_NAME
            is CertificateExpiredException -> Failure.Kind.CERTIFICATE_EXPIRED
            is CertificateNotYetValidException -> Failure.Kind.CERTIFICATE_NOT_YET_VALID
            is CertPathValidatorException -> when (e.reason) {
                CertPathValidatorException.BasicReason.EXPIRED -> Failure.Kind.CERTIFICATE_EXPIRED
                CertPathValidatorException.BasicReason.NOT_YET_VALID -> Failure.Kind.CERTIFICATE_NOT_YET_VALID
                else -> { certificate = true; null }
            }
            is CertificateException -> {
                certificate = true
                if (namesAnother(e)) Failure.Kind.CERTIFICATE_NAME else null
            }
            is HttpFailure -> {
                if (e.host.isNotEmpty()) host = e.host
                null
            }
            is UnknownHostException -> Failure.Kind.HOST_UNKNOWN
            is ConnectException, is NoRouteToHostException -> Failure.Kind.HOST_UNREACHABLE
            is SocketTimeoutException -> Failure.Kind.HOST_SILENT
            is HttpStatus -> Failure.Kind.HOST_STATUS
            is FileNotFoundException -> Failure.Kind.FILE_MISSING
            is MediaParser.ParsingException -> Failure.Kind.FILE_UNREADABLE
            is SecurityException -> if (localTrack(url)) Failure.Kind.FILE_UNREADABLE else null
            else -> {
                if (e is SSLException) secure = true
                null
            }
        }
        if (kind != null) {
            return if (kind.named && host.isEmpty()) Failure(Failure.Kind.UNKNOWN) else Failure(kind, host, (e as? HttpStatus)?.code ?: 0)
        }
        e = e.cause
    }
    return when {
        certificate && host.isNotEmpty() -> Failure(Failure.Kind.CERTIFICATE_TRUST, host)
        secure && host.isNotEmpty() -> Failure(Failure.Kind.NOT_SECURE, host)
        else -> Failure(Failure.Kind.UNKNOWN)
    }
}

/** A certificate error that says it is for another name, as a handshake words it where the host is an address. */
private fun namesAnother(e: Throwable): Boolean {
    val said = e.message?.lowercase().orEmpty()
    return "subject alternative" in said || "subjectaltname" in said || "hostname" in said
}

/** The words for the screen. */
internal fun Failure.say(context: Context): String = when (kind) {
    Failure.Kind.UNKNOWN -> context.getString(R.string.failed)
    Failure.Kind.AUDIO_BUSY -> context.getString(R.string.failed_audio)
    Failure.Kind.CERTIFICATE_NAME -> context.getString(R.string.failed_certificate_name, host)
    Failure.Kind.CERTIFICATE_EXPIRED -> context.getString(R.string.failed_certificate_expired, host)
    Failure.Kind.CERTIFICATE_NOT_YET_VALID -> context.getString(R.string.failed_certificate_not_yet_valid, host)
    Failure.Kind.CERTIFICATE_TRUST -> context.getString(R.string.failed_certificate_trust, host)
    Failure.Kind.NOT_SECURE -> context.getString(R.string.failed_secure, host)
    Failure.Kind.HOST_UNKNOWN -> context.getString(R.string.failed_host_unknown, host)
    Failure.Kind.HOST_UNREACHABLE -> context.getString(R.string.failed_host_unreachable, host)
    Failure.Kind.HOST_SILENT -> context.getString(R.string.failed_host_silent, host)
    Failure.Kind.HOST_STATUS -> context.getString(R.string.failed_host_status, host, code)
    Failure.Kind.FILE_MISSING -> context.getString(R.string.failed_file_missing)
    Failure.Kind.FILE_UNREADABLE -> context.getString(R.string.failed_file_unreadable)
}
