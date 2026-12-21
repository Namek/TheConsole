package net.namekdev.theconsole.utils

import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DatabaseTest {
	@Rule
	@JvmField
	val tempFolder = TemporaryFolder()

	@Test
	fun persistsUtf8ValuesAtomicallyWithoutLeavingOrphanTempFiles() {
		val settingsDir = tempFolder.newFolder("db-utf8").toPath()
		val dbPath = settingsDir.resolve("settings.db")

		val db = Database()
		db.load(dbPath.toString())
		val section = db.scriptsSection.getSection("i18n", true)
		section.set("greeting", "Cześć świat — 日本語 / 🚀")
		section.set("path", "C:/Users/user's/zażółć gęślą jaźń")
		section.save()

		// Only settings.db should exist in settingsDir — no leftover .tmp files
		val filesInDir = Files.list(settingsDir).use { stream ->
			stream.map { it.fileName.toString() }.toList()
		}
		assertEquals("No orphan temp files should remain after save()", listOf("settings.db"), filesInDir)

		// Reload into a fresh Database instance and verify exact UTF-8 round-trip
		val reloaded = Database()
		reloaded.load(dbPath.toString())
		val reloadedSection = reloaded.scriptsSection.getSection("i18n", false)
		assertEquals("Cześć świat — 日本語 / 🚀", reloadedSection.get("greeting"))
		assertEquals("C:/Users/user's/zażółć gęślą jaźń", reloadedSection.get("path"))
	}

	@Test
	fun concurrentMultiThreadedWritesAndSavesProduceValidParseableJson() {
		val settingsDir = tempFolder.newFolder("db-concurrent").toPath()
		val dbPath = settingsDir.resolve("settings.db")

		val db = Database()
		db.load(dbPath.toString())

		val threadCount = 6
		val iterations = 40
		val pool = Executors.newFixedThreadPool(threadCount)
		val startLatch = CountDownLatch(1)
		try {
			val futures = (0 until threadCount).map { tid ->
				pool.submit(Callable {
					startLatch.await()
					val section = db.modulesSection.getSection("mod_$tid", true)
					for (i in 0 until iterations) {
						section.set("k_$i", "val_${tid}_${i}_żółć")
						if (i % 4 == 0) {
							section.remove("k_${i / 2}")
						}
						if (i % 5 == 0 || i == iterations - 1) {
							section.save()
						}
					}
				})
			}

			startLatch.countDown()
			futures.forEach { it.get(15, TimeUnit.SECONDS) }
		} finally {
			pool.shutdownNow()
		}

		// Final save & reload must parse cleanly with no ConcurrentModificationException or ParseException
		db.save()
		val reloaded = Database()
		reloaded.load(dbPath.toString())

		for (tid in 0 until threadCount) {
			val section = reloaded.modulesSection.getSection("mod_$tid", false)
			val lastKey = "k_${iterations - 1}"
			assertTrue("Expected $lastKey in mod_$tid", section.has(lastKey))
			assertEquals("val_${tid}_${iterations - 1}_żółć", section.get(lastKey))
		}

		val remainingFiles = Files.list(settingsDir).use { stream ->
			stream.map { it.fileName.toString() }.toList()
		}
		assertEquals("No orphan temp files should remain after concurrent saves", listOf("settings.db"), remainingFiles)
	}
}
