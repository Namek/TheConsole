package net.namekdev.theconsole.utils

import java.io.File
import java.net.URISyntaxException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.ArrayList
import java.util.Arrays
import java.util.List
import java.util.Locale
import java.util.regex.Pattern
import java.util.stream.Collectors

abstract class PathUtils {
	public static final String OS_NAME = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
	public static final boolean IS_WINDOWS = OS_NAME.contains("win")
	public static final boolean IS_MAC = OS_NAME.contains("mac")

	public static final Path appSettingsDir = resolveAppSettingsDir(
		OS_NAME,
		System.getenv("AppData"),
		System.getenv("XDG_CONFIG_HOME"),
		System.getProperty("user.home", ".")
	)
	public static final Path scriptsDir = appSettingsDir.resolve("scripts")

	public static final Path workingDir = resolveWorkingDir()

	def static Path resolveAppSettingsDir(String osName, String appDataEnv, String xdgConfigHome, String userHome) {
		val os = if (osName !== null) osName.toLowerCase(Locale.ROOT) else ""
		val home = if (userHome !== null && !userHome.empty) userHome else "."

		if (os.contains("win")) {
			if (appDataEnv !== null && !appDataEnv.empty) {
				return Paths.get(appDataEnv, "TheConsole")
			}
			return Paths.get(home, "AppData", "Roaming", "TheConsole")
		}
		else if (os.contains("mac")) {
			return Paths.get(home, "Library", "Application Support", "TheConsole")
		}
		else {
			if (xdgConfigHome !== null && !xdgConfigHome.empty) {
				return Paths.get(xdgConfigHome, "TheConsole")
			}
			return Paths.get(home, ".config", "TheConsole")
		}
	}

	def private static Path resolveWorkingDir() {
		try {
			val codeSource = typeof(PathUtils).getProtectionDomain()?.getCodeSource()
			if (codeSource !== null && codeSource.getLocation() !== null) {
				return Paths.get(codeSource.getLocation().toURI())
			}
		}
		catch (URISyntaxException exc) { }
		catch (Exception exc) { }

		return Paths.get("").toAbsolutePath()
	}

	def static String normalize(String path) {
		return path.replace('\\', '/').replace('//', '/')
	}

	def static String normalize(Path path) {
		return normalize(path.toString)
	}

	/**
	 * When given path exists then:
	 * <ol>
	 *  <li>if letter-case is improper then fixed case is returned
	 *  <li>if letter-case is same then path with added slash on the end is returned
	 *  <li>if it already contains slash on the end then folder contents list is returned
	 * </ol>
	 *
	 * Otherwise, it tries to suggest completion list based on parent path contents,
	 * e.g. for {@code C:/Window} it will yield {@code C:/Windows}.
	 */
	def static String[] suggestPathCompletion(String absolutePath) {
		val suggestions = new ArrayList<String>
		if (absolutePath === null || absolutePath.empty) {
			return suggestions
		}

		// first, try to complete what's given
		val givenFile = new File(absolutePath)
		val givenPathExists = givenFile.exists
		if (givenPathExists) {
			val path = normalize(givenFile.absolutePath)
			val givenPathEndsWithSlash = absolutePath.endsWith("/") || absolutePath.endsWith("\\")

			// check for letter case
			if (!path.equals(absolutePath) && !(path + '/').equals(absolutePath)) {
				suggestions.add(path)
				return suggestions
			}
			else if (!givenPathEndsWithSlash) {
				suggestions.add(path + '/')
				return suggestions
			}
		}

		// now try to cut out a segment placed after latest path delimiter ('/' or '\')
		val normalizedInput = normalize(absolutePath)
		val segments = normalizedInput.split("/")
		var folderPath = Arrays.stream(segments)
			.limit(if (givenPathExists) segments.length else Math.max(0, segments.length - 1))
			.collect(Collectors.joining("/"))

		if (folderPath.empty && normalizedInput.startsWith("/")) {
			folderPath = "/"
		}

		val file = new File(folderPath)
		if (file.isDirectory) {
			val rawContents = file.list
			if (rawContents === null) {
				return suggestions
			}

			var List<String> contents = Arrays.asList(rawContents)
			if (!givenPathExists && segments.length > 0) {
				val completionSegment = segments.get(segments.length - 1)

				// list all matching contents of directory
				val caseInsensitiveStartsWith = Pattern.compile(
					'^' + Pattern.quote(completionSegment),
					Pattern.UNICODE_CHARACTER_CLASS.bitwiseOr(Pattern.CASE_INSENSITIVE)
				)

				val resolvedFolderPath = folderPath
				contents = contents
					.filter[path |
						val npath = normalize(resolvedFolderPath + '/' + path)
						val fileName = npath.substring(npath.lastIndexOf('/') + 1)
						caseInsensitiveStartsWith.matcher(fileName).find
					].toList
			}

			suggestions.addAll(contents.map[path | normalize(new File(file, path).absolutePath)])
		}

		return suggestions.stream.distinct.collect(Collectors.toList)
	}

	/**
	 * Removes path relativeness (e.g. {@code 'cd/../cd'} is replaced to {@code cd}).
	 */
	def static String toCanonicalPath(File file) {
		return Paths.get(file.canonicalPath).normalize.toString
	}

	/**
	 * Removes path relativeness (e.g. {@code 'cd/../cd'} is replaced to {@code cd}).
	 */
	def static String toCanonicalPath(String path) {
		return toCanonicalPath(new File(path))
	}
}
