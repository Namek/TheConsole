package net.namekdev.theconsole.utils

import java.io.File
import java.net.URISyntaxException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale
import java.util.regex.Pattern

object PathUtils {
	private val SLASH_SPLIT_PATTERN = Pattern.compile("/")

	@JvmField
	val OS_NAME: String = System.getProperty("os.name", "").lowercase(Locale.ROOT)
	@JvmField
	val IS_WINDOWS: Boolean = OS_NAME.contains("win")
	@JvmField
	val IS_MAC: Boolean = OS_NAME.contains("mac")

	@JvmField
	val appSettingsDir: Path = resolveAppSettingsDir(
		OS_NAME,
		System.getenv("AppData"),
		System.getenv("XDG_CONFIG_HOME"),
		System.getProperty("user.home", "."),
	)

	@JvmField
	val scriptsDir: Path = appSettingsDir.resolve("scripts")

	@JvmField
	val workingDir: Path = resolveWorkingDir()

	@JvmStatic
	fun resolveAppSettingsDir(
		osName: String?,
		appDataEnv: String?,
		xdgConfigHome: String?,
		userHome: String?,
	): Path {
		val os = osName?.lowercase(Locale.ROOT) ?: ""
		val home = if (!userHome.isNullOrEmpty()) userHome else "."

		return when {
			os.contains("win") -> {
				if (!appDataEnv.isNullOrEmpty()) {
					Paths.get(appDataEnv, "TheConsole")
				} else {
					Paths.get(home, "AppData", "Roaming", "TheConsole")
				}
			}
			os.contains("mac") -> Paths.get(home, "Library", "Application Support", "TheConsole")
			else -> {
				if (!xdgConfigHome.isNullOrEmpty()) {
					Paths.get(xdgConfigHome, "TheConsole")
				} else {
					Paths.get(home, ".config", "TheConsole")
				}
			}
		}
	}

	private fun resolveWorkingDir(): Path {
		try {
			val codeSource = PathUtils::class.java.protectionDomain?.codeSource
			if (codeSource?.location != null) {
				return Paths.get(codeSource.location.toURI())
			}
		} catch (_: URISyntaxException) {
		} catch (_: Exception) {
		}

		return Paths.get("").toAbsolutePath()
	}

	@JvmStatic
	fun normalize(path: String): String = path.replace('\\', '/').replace("//", "/")

	@JvmStatic
	fun normalize(path: Path): String = normalize(path.toString())

	/**
	 * When given path exists then:
	 * 1. if letter-case is improper then fixed case is returned
	 * 2. if letter-case is same then path with added slash on the end is returned
	 * 3. if it already contains slash on the end then folder contents list is returned
	 *
	 * Otherwise, it tries to suggest completion list based on parent path contents,
	 * e.g. for `C:/Window` it will yield `C:/Windows`.
	 */
	@JvmStatic
	fun suggestPathCompletion(absolutePath: String?): Array<String> {
		if (absolutePath.isNullOrEmpty()) {
			return emptyArray()
		}

		// first, try to complete what's given
		val givenFile = File(absolutePath)
		val givenPathExists = givenFile.exists()
		if (givenPathExists) {
			val path = normalize(givenFile.absolutePath)
			val givenPathEndsWithSlash = absolutePath.endsWith("/") || absolutePath.endsWith("\\")

			// check for letter case
			if (path != absolutePath && "$path/" != absolutePath) {
				return arrayOf(path)
			} else if (!givenPathEndsWithSlash) {
				return arrayOf("$path/")
			}
		}

		// now try to cut out a segment placed after latest path delimiter ('/' or '\')
		val normalizedInput = normalize(absolutePath)
		val segments = SLASH_SPLIT_PATTERN.split(normalizedInput)
		val segmentLimit = if (givenPathExists) segments.size else (segments.size - 1).coerceAtLeast(0)
		var folderPath = segments.take(segmentLimit).joinToString("/")

		if (folderPath.isEmpty() && normalizedInput.startsWith("/")) {
			folderPath = "/"
		}

		val file = File(folderPath)
		if (!file.isDirectory) {
			return emptyArray()
		}

		val rawContents = file.list() ?: return emptyArray()
		var contents = rawContents.toList()

		if (!givenPathExists && segments.isNotEmpty()) {
			val completionSegment = segments.last()

			// list all matching contents of directory
			val caseInsensitiveStartsWith = Pattern.compile(
				"^" + Pattern.quote(completionSegment),
				Pattern.UNICODE_CHARACTER_CLASS or Pattern.CASE_INSENSITIVE,
			)

			val resolvedFolderPath = folderPath
			contents = contents.filter { name ->
				val npath = normalize("$resolvedFolderPath/$name")
				val fileName = npath.substring(npath.lastIndexOf('/') + 1)
				caseInsensitiveStartsWith.matcher(fileName).find()
			}
		}

		return contents
			.map { name -> normalize(File(file, name).absolutePath) }
			.distinct()
			.toTypedArray()
	}

	/**
	 * Removes path relativeness (e.g. `'cd/../cd'` is replaced to `cd`).
	 */
	@JvmStatic
	fun toCanonicalPath(file: File): String = Paths.get(file.canonicalPath).normalize().toString()

	/**
	 * Removes path relativeness (e.g. `'cd/../cd'` is replaced to `cd`).
	 */
	@JvmStatic
	fun toCanonicalPath(path: String): String = toCanonicalPath(File(path))
}
