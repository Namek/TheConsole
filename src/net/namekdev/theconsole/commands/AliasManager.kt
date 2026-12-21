package net.namekdev.theconsole.commands

import java.util.concurrent.ConcurrentSkipListMap
import net.namekdev.theconsole.utils.api.IDatabase.ISectionAccessor

class AliasManager(aliasStorage: ISectionAccessor) {
	private val aliases = ConcurrentSkipListMap<String, String>()

	init {
		val root = aliasStorage.root
		if (root.size() > 0) {
			root.asObject().forEach { node ->
				put(node.name, node.value.asString())
			}
		}
	}

	fun get(aliasName: String): String? = aliases[aliasName]

	fun put(aliasName: String, command: String) {
		aliases[aliasName] = command
	}

	fun remove(aliasName: String, @Suppress("UNUSED_PARAMETER") command: String? = null) {
		aliases.remove(aliasName)
	}

	fun has(aliasName: String): Boolean = aliases.containsKey(aliasName)

	val allAliasNames: List<String>
		get() = ArrayList(aliases.keys)

	val aliasCount: Int
		get() = aliases.size

	fun findAliasesStartingWith(aliasNamePart: String, outAliases: MutableList<String>) {
		if (aliasNamePart.isEmpty()) return

		for (aliasName in aliases.tailMap(aliasNamePart, true).keys) {
			if (aliasName.startsWith(aliasNamePart)) {
				outAliases.add(aliasName)
			} else {
				break
			}
		}
	}
}
