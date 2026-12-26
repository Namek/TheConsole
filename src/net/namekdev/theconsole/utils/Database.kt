package net.namekdev.theconsole.utils

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject
import com.eclipsesource.json.JsonValue
import com.eclipsesource.json.ParseException
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import net.namekdev.theconsole.utils.api.IDatabase
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

/**
 * Reads database file once. Gives a possibility to overwrite it.
 * Simple abstraction made for future security purposes.
 *
 * @author Namek
 */
open class Database : IDatabase {
	protected open val aliasesSectionName = "aliases"
	protected open val scriptsSectionName = "scripts"
	protected open val modulesSectionName = "modules"
	protected open val viewSectionName = "view"

	internal val dbLock = Any()
	private val saveLock = Any()

	private var file: File? = null
	@JvmField
	var content: JsonObject = Json.`object`()

	override fun load(path: String) {
		synchronized(saveLock) {
			synchronized(dbLock) {
				val targetFile = File(path)
				file = targetFile
				targetFile.parentFile?.mkdirs()

				if (!targetFile.exists()) {
					try {
						targetFile.createNewFile()
					} catch (e: IOException) {
						e.printStackTrace()
					}
				}

				var parsedContent: JsonValue? = null

				if (targetFile.exists()) {
					try {
						Files.newBufferedReader(targetFile.toPath(), StandardCharsets.UTF_8).use { reader ->
							parsedContent = Json.parse(reader).asObject()
						}
					} catch (exc: ParseException) {
						if (targetFile.length() > 0) {
							// TODO maybe copy file?
							exc.printStackTrace()
							this.content = Json.`object`()
							throw RuntimeException("Couldn't parse $targetFile: ${exc.message}", exc)
						}
					}
				}

				this.content = parsedContent?.asObject() ?: Json.`object`()
			}
		}
	}

	override fun save() {
		synchronized(saveLock) {
			val targetPath: Path
			val serialized: String
			synchronized(dbLock) {
				val targetFile = file ?: return
				targetPath = targetFile.toPath().toAbsolutePath().normalize()
				serialized = content.toString()
			}

			val parentDir = targetPath.parent
			var tmpFile: Path? = null
			try {
				if (parentDir != null) {
					Files.createDirectories(parentDir)
				}
				tmpFile = Files.createTempFile(parentDir, "${targetPath.fileName}.", ".tmp")
				Files.writeString(tmpFile, serialized, StandardCharsets.UTF_8)
				try {
					Files.move(
						tmpFile,
						targetPath,
						StandardCopyOption.REPLACE_EXISTING,
						StandardCopyOption.ATOMIC_MOVE,
					)
				} catch (_: AtomicMoveNotSupportedException) {
					Files.move(tmpFile, targetPath, StandardCopyOption.REPLACE_EXISTING)
				}
				tmpFile = null
			} catch (e: IOException) {
				e.printStackTrace()
			} finally {
				tmpFile?.let { leftover ->
					try {
						Files.deleteIfExists(leftover)
					} catch (_: IOException) {
					}
				}
			}
		}
	}

	override fun getSection(section: String, createIfDoesntExist: Boolean): ISectionAccessor =
		synchronized(dbLock) {
			getSection(content, section, createIfDoesntExist)
		}

	override val aliasesSection: ISectionAccessor
		get() = getSection(aliasesSectionName, true)

	override val scriptsSection: ISectionAccessor
		get() = getSection(scriptsSectionName, true)

	override val modulesSection: ISectionAccessor
		get() = getSection(modulesSectionName, true)

	override val viewSection: ISectionAccessor
		get() = getSection(viewSectionName, true)

	private fun getSection(root: JsonObject, section: String, createIfDoesntExist: Boolean): SectionAccessor =
		synchronized(dbLock) {
			val tree = if (createIfDoesntExist) {
				JsonUtils.getOrCreateChildObject(root.asObject(), section)
			} else {
				root.get(section).asObject()
			}
			SectionAccessor(this, tree)
		}

	class SectionAccessor(
		private val database: Database,
		root: JsonObject,
	) : ISectionAccessor {
		private var rootObj: JsonObject = root

		override var root: JsonObject
			get() = synchronized(database.dbLock) { rootObj }
			set(value) {
				synchronized(database.dbLock) {
					rootObj = value
				}
			}

		override fun <T> withRootLocked(action: (JsonObject) -> T): T =
			synchronized(database.dbLock) {
				action(rootObj)
			}

		override fun has(key: String): Boolean =
			synchronized(database.dbLock) {
				val value = rootObj.get(key)
				value != null && !value.isNull
			}

		override fun get(key: String): String? = get(key, false)

		override fun get(key: String, emptyStringIfDoesntExist: Boolean): String? =
			synchronized(database.dbLock) {
				val value = rootObj.get(key)
				if (value != null && !value.isNull) {
					value.asString()
				} else if (emptyStringIfDoesntExist) {
					""
				} else {
					null
				}
			}

		override fun set(key: String, value: String?) {
			synchronized(database.dbLock) {
				if (value == null) {
					rootObj.remove(key)
				} else {
					rootObj.set(key, value)
				}
			}
		}

		override fun remove(key: String) {
			synchronized(database.dbLock) {
				rootObj.remove(key)
			}
		}

		override fun save() {
			database.save()
		}

		override fun getSection(section: String, createIfDoesntExist: Boolean): ISectionAccessor =
			synchronized(database.dbLock) {
				database.getSection(rootObj, section, createIfDoesntExist)
			}

		// FIXME? This one's name doesn't fit in this local context but I didn't want to create
		// some weird OOP templatish or compositional abstraction for it - for now. :)
		override fun getGlobalStorage(storageName: String): ISectionAccessor =
			synchronized(database.dbLock) {
				database.getSection(database.content, storageName, true)
			}
	}
}
