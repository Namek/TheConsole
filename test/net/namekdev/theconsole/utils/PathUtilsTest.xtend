package net.namekdev.theconsole.utils

import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

import static org.junit.Assert.*

class PathUtilsTest {
	@Rule
	public val TemporaryFolder tempFolder = new TemporaryFolder()

	@Test
	def void normalize() {
		assertEquals('C:/Windows/Fonts', PathUtils.normalize('''C:/Windows\Fonts'''))
		assertEquals('/Users/test/scripts', PathUtils.normalize('/Users//test/scripts'))
	}

	@Test
	def void completePathToOneOption() {
		val root = tempFolder.root.toPath
		Files.createDirectory(root.resolve("Windows"))
		Files.createDirectory(root.resolve("Program Files"))
		Files.createDirectory(root.resolve("Users"))

		val inputPath = PathUtils.normalize(root) + "/window"
		val expectedCompletion = PathUtils.normalize(root.resolve("Windows").toAbsolutePath)

		val suggestions = PathUtils.suggestPathCompletion(inputPath)
		assertEquals(1, suggestions.length)
		assertEquals(expectedCompletion, suggestions.get(0))
	}

	@Test
	def void completePathToEndWithSlash() {
		val dir = tempFolder.newFolder("Windows")
		val inputPath = PathUtils.normalize(dir.absolutePath)

		val suggestions = PathUtils.suggestPathCompletion(inputPath)

		assertEquals(1, suggestions.length)
		assertEquals(inputPath + "/", suggestions.get(0))
	}

	@Test
	def void completePathToListContents() {
		val root = tempFolder.root.toPath
		val folderContents = #["Windows", "Program Files", "Users"]
		for (name : folderContents) {
			Files.createDirectory(root.resolve(name))
		}

		val inputPath = PathUtils.normalize(root.toAbsolutePath) + "/"
		val suggestions = PathUtils.suggestPathCompletion(inputPath)

		assertEquals(folderContents.size, suggestions.length)
		for (child : folderContents) {
			val expectedPath = inputPath + child
			assertTrue("Expected " + expectedPath + " in " + suggestions, suggestions.contains(expectedPath))
		}
	}

	@Test
	def void completePathWithSpace() {
		val usersDir = tempFolder.newFolder("Users").toPath
		Files.createDirectory(usersDir.resolve("All Users"))
		Files.createDirectory(usersDir.resolve("Something else"))

		val inputPath = PathUtils.normalize(usersDir.toAbsolutePath) + "/all"
		val expectedCompletion = PathUtils.normalize(usersDir.resolve("All Users").toAbsolutePath)

		val suggestions = PathUtils.suggestPathCompletion(inputPath)

		assertEquals(1, suggestions.length)
		assertEquals(expectedCompletion, suggestions.get(0))
	}

	@Test
	def void handlesEmptyAndRegexCharactersSafely() {
		assertEquals(0, PathUtils.suggestPathCompletion("").length)
		assertEquals(0, PathUtils.suggestPathCompletion(null).length)

		val root = tempFolder.root.toPath
		Files.createDirectory(root.resolve("app(1)+test"))
		val inputPath = PathUtils.normalize(root.toAbsolutePath) + "/app(1)"

		val suggestions = PathUtils.suggestPathCompletion(inputPath)
		assertEquals(1, suggestions.length)
		assertEquals(PathUtils.normalize(root.resolve("app(1)+test").toAbsolutePath), suggestions.get(0))
	}

	@Test
	def void resolvesAppSettingsDirPerPlatform() {
		assertEquals(
			Paths.get("C:/Users/alice/AppData/Roaming", "TheConsole"),
			PathUtils.resolveAppSettingsDir("Windows 11", "C:/Users/alice/AppData/Roaming", null, "C:/Users/alice")
		)
		assertEquals(
			Paths.get("/Users/alice", "Library", "Application Support", "TheConsole"),
			PathUtils.resolveAppSettingsDir("Mac OS X", null, null, "/Users/alice")
		)
		assertEquals(
			Paths.get("/home/alice/.config", "TheConsole"),
			PathUtils.resolveAppSettingsDir("Linux", null, null, "/home/alice")
		)
		assertEquals(
			Paths.get("/custom/xdg", "TheConsole"),
			PathUtils.resolveAppSettingsDir("Linux", null, "/custom/xdg", "/home/alice")
		)
	}
}
