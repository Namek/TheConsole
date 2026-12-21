package net.namekdev.theconsole.utils

import com.eclipsesource.json.Json
import com.eclipsesource.json.JsonObject

object JsonUtils {
	@JvmStatic
	fun getOrCreateChildObject(root: JsonObject, key: String): JsonObject {
		var tree = root.asObject().get(key)
		if (tree == null) {
			tree = Json.`object`()
			root.add(key, tree)
		}
		return tree.asObject()
	}
}
