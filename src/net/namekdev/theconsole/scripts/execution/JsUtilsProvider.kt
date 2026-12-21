package net.namekdev.theconsole.scripts.execution

import java.awt.Desktop
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.PrintWriter
import java.io.Writer
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import net.namekdev.theconsole.state.api.IConsoleContext
import net.namekdev.theconsole.utils.AudioFilePlayer
import net.namekdev.theconsole.utils.PathUtils
import net.namekdev.theconsole.utils.api.IAudioFilePlayer

class JsUtilsProvider @JvmOverloads constructor(
	consoleContext: IConsoleContext,
	private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
	private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
	private val errorStream = PrintWriter(object : Writer() {
		private val sb = StringBuilder()

		override fun write(cbuf: CharArray, off: Int, len: Int) {
			synchronized(lock) {
				for (i in off until off + len) {
					when (val ch = cbuf[i]) {
						'\r' -> continue
						'\n' -> {
							consoleContext.output.addErrorEntry(sb.toString())
							sb.setLength(0)
						}
						else -> sb.append(ch)
					}
				}
			}
		}

		override fun flush() {
			synchronized(lock) {
				if (sb.isNotEmpty()) {
					consoleContext.output.addErrorEntry(sb.toString())
					sb.setLength(0)
				}
			}
		}

		override fun close() {
			flush()
		}
	}, true)

	@JvmField
	val audioFilePlayer: IAudioFilePlayer = AudioFilePlayer()

	/**
	 * Joins strings by single space between and quoting args containing any space.
	 * @param arr list of values
	 * @return joined quoted strings
	 */
	fun argsToString(arr: List<*>?): String =
		arr?.joinToString(" ") { raw ->
			val arg = raw?.toString() ?: ""
			if (arg.isEmpty() || arg.contains(' ')) "\"$arg\"" else arg
		} ?: ""

	/**
	 * Joins strings by single space between and quoting args containing any space.
	 */
	@JvmOverloads
	fun argsToString(arr: Array<String>, beginIndex: Int = 0): String {
		val sb = StringBuilder()
		for (i in beginIndex until arr.size) {
			val arg = arr[i]
			if (arg.isEmpty() || arg.contains(' ')) {
				sb.append('"').append(arg).append('"')
			} else {
				sb.append(arg)
			}
			if (i < arr.size - 1) {
				sb.append(' ')
			}
		}
		return sb.toString()
	}

	fun getClassName(obj: Any?): String? = obj?.javaClass?.name

	@JvmOverloads
	fun requestUrl(url: String?, method: String? = "GET"): String? {
		if (url == null) {
			return null
		}
		if (url.contains(' ')) {
			errorStream.println("Utils.requestUrl() received url containing spaces. Use encodeURI() !")
			errorStream.flush()
			return null
		}

		var con: HttpURLConnection? = null
		return try {
			val obj = URI.create(url).toURL()
			con = (obj.openConnection() as HttpURLConnection).apply {
				connectTimeout = connectTimeoutMs
				readTimeout = readTimeoutMs
				requestMethod = method ?: "GET"
			}

			con.responseCode

			BufferedReader(InputStreamReader(con.inputStream, StandardCharsets.UTF_8)).use { reader ->
				val sb = StringBuilder()
				var line = reader.readLine()
				while (line != null) {
					sb.append(line)
					line = reader.readLine()
				}
				sb.toString()
			}
		} catch (exc: Exception) {
			exc.printStackTrace(errorStream)
			errorStream.flush()
			null
		} finally {
			con?.disconnect()
		}
	}

	fun execAsync(filepath: String?) {
		if (filepath.isNullOrBlank()) {
			return
		}
		val parts = splitCommandLine(filepath)
		if (parts.isEmpty()) {
			return
		}
		try {
			ProcessBuilder(parts)
				.redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(ProcessBuilder.Redirect.DISCARD)
				.start()
		} catch (e: IOException) {
			e.printStackTrace(errorStream)
			errorStream.flush()
		}
	}

	fun exec(filepath: String?): Int {
		if (filepath.isNullOrBlank()) {
			return -1
		}
		val parts = splitCommandLine(filepath)
		if (parts.isEmpty()) {
			return -1
		}
		return try {
			val process = ProcessBuilder(parts)
				.redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(ProcessBuilder.Redirect.DISCARD)
				.start()
			process.waitFor()
		} catch (e: Exception) {
			e.printStackTrace(errorStream)
			errorStream.flush()
			-1
		}
	}

	fun openUrl(url: String?) {
		if (url == null) {
			return
		}
		if (url.contains(' ')) {
			errorStream.println("Utils.requestUrl() received url containing spaces. Use encodeURI() !")
			errorStream.flush()
			return
		}

		val desktop = Desktop.getDesktop()
		try {
			desktop.browse(URI(url))
		} catch (e: Exception) {
			e.printStackTrace(errorStream)
			errorStream.flush()
		}
	}

	fun assertError(condition: Boolean?, error: String?) {
		if (condition != true) {
			throw ScriptAssertError(error ?: "", true)
		}
	}

	fun assertInfo(condition: Boolean?, text: String?) {
		if (condition != true) {
			throw ScriptAssertError(text ?: "", false)
		}
	}

	fun completePath(absolutePath: String?): Array<String> = PathUtils.suggestPathCompletion(absolutePath)

	fun dispose() {
		(audioFilePlayer as? AutoCloseable)?.close()
	}

	companion object {
		const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
		const val DEFAULT_READ_TIMEOUT_MS = 10_000

		internal fun splitCommandLine(commandLine: String): List<String> {
			val args = ArrayList<String>()
			val current = StringBuilder()
			var inQuotes = false
			var quoteChar = '\u0000'

			for (c in commandLine) {
				if (inQuotes) {
					if (c == quoteChar) {
						inQuotes = false
					} else {
						current.append(c)
					}
				} else if (c == '"' || c == '\'') {
					inQuotes = true
					quoteChar = c
				} else if (Character.isWhitespace(c)) {
					if (current.isNotEmpty()) {
						args.add(current.toString())
						current.setLength(0)
					}
				} else {
					current.append(c)
				}
			}
			if (current.isNotEmpty()) {
				args.add(current.toString())
			}
			return args
		}
	}
}
