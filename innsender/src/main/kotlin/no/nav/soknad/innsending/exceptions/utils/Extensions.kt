package no.nav.soknad.innsending.exceptions.utils

import io.netty.channel.ConnectTimeoutException
import org.springframework.core.codec.DecodingException
import org.springframework.http.converter.HttpMessageNotReadableException
import java.net.SocketTimeoutException
import java.net.http.HttpTimeoutException
import java.util.concurrent.TimeoutException

val Throwable.messageForLog: String
	get() = this.message ?: this.cause?.message ?: this.suppressed.firstOrNull()?.message ?: this.javaClass.simpleName

fun Throwable.causeChain(limit: Int = 10): List<Throwable> =
	generateSequence(this) { current -> current.cause?.takeIf { it !== current } }.take(limit).toList()

fun Throwable.isTimeout(): Boolean =
	this is SocketTimeoutException || this is HttpTimeoutException || this is TimeoutException ||
		this is ConnectTimeoutException || this is io.netty.handler.timeout.TimeoutException

fun Throwable.isDecodingFailure(): Boolean =
	this is HttpMessageNotReadableException || this is DecodingException ||
		javaClass.name.startsWith("com.fasterxml.jackson.") || javaClass.name.startsWith("tools.jackson.")
