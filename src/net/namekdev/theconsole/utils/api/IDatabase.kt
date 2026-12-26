package net.namekdev.theconsole.utils.api

import com.eclipsesource.json.JsonObject

interface IDatabase {
	fun load(path: String)
	fun save()
	fun getSection(section: String, createIfDoesntExist: Boolean): ISectionAccessor
	val aliasesSection: ISectionAccessor
	val scriptsSection: ISectionAccessor
	val modulesSection: ISectionAccessor
	val viewSection: ISectionAccessor

	interface ISectionAccessor {
		var root: JsonObject

		fun <T> withRootLocked(action: (JsonObject) -> T): T = action(root)

		fun has(key: String): Boolean
		fun get(key: String): String?
		fun get(key: String, emptyStringIfDoesntExist: Boolean): String?
		fun set(key: String, value: String?)
		fun remove(key: String)
		fun save()
		fun getSection(section: String, createIfDoesntExist: Boolean): ISectionAccessor

		// FIXME? This one's name doesn't fit in this local context but I didn't want to create
		// some weird OOP templatish or compositional abstraction for it - for now. :)
		fun getGlobalStorage(storageName: String): ISectionAccessor
	}
}
