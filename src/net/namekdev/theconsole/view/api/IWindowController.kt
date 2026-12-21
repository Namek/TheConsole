package net.namekdev.theconsole.view.api

interface IWindowController {
	var isVisible: Boolean

	fun setPosition(x: Int, y: Int)
	val x: Int
	val y: Int

	fun setSize(width: Int, height: Int)
	val width: Int
	val height: Int

	var opacity: Float
}
